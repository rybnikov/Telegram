package org.telegram.messenger.checklist;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/** The cased WordPiece vocabulary and six labels belong to the bundled checklist model. */
public final class ChecklistModel implements AutoCloseable {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+(?:[-‑'’][\\p{L}\\p{N}]+|(?<=\\p{Nd})[.,:/](?=\\p{Nd})\\p{Nd}+)*|[^\\s\\p{Z}\\u0085]");
    private static final int MAX_TOKENS = 512;
    private static final int UNKNOWN = 1, CLS = 2, SEP = 3;
    private final Map<String, Integer> vocab = new HashMap<>();
    private final OrtEnvironment environment;
    private final OrtSession session;

    public static final class Draft {
        public final List<String> items = new ArrayList<>();
        public String title = "";
        public boolean review;
        public boolean detachedNegation;
        public boolean explicitItems;

        /** The editor must keep user-specified or explicitly confirmed boundaries intact. */
        public static Draft lines(List<String> lines, boolean review) {
            Draft draft = new Draft();
            draft.items.addAll(lines);
            draft.review = review;
            draft.explicitItems = true;
            return draft;
        }
    }

    public ChecklistModel(byte[] graph, InputStream vocabulary) throws IOException, OrtException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(vocabulary, StandardCharsets.UTF_8))) {
            int id = 0;
            String line;
            while ((line = reader.readLine()) != null) vocab.put(line, id++);
        }
        environment = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            session = environment.createSession(graph, options);
        }
    }

    private static boolean separate(int cp) {
        int type = Character.getType(cp);
        return (cp >= 33 && cp <= 47) || (cp >= 58 && cp <= 64) || (cp >= 91 && cp <= 96)
            || (cp >= 123 && cp <= 126) || (type >= Character.DASH_PUNCTUATION && type <= Character.OTHER_PUNCTUATION)
            || type == Character.INITIAL_QUOTE_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION
            || (cp >= 0x4e00 && cp <= 0x9fff) || (cp >= 0x3400 && cp <= 0x4dbf)
            || (cp >= 0x20000 && cp <= 0x2a6df) || (cp >= 0x2a700 && cp <= 0x2b73f)
            || (cp >= 0x2b740 && cp <= 0x2b81f) || (cp >= 0x2b820 && cp <= 0x2ceaf)
            || (cp >= 0xf900 && cp <= 0xfaff) || (cp >= 0x2f800 && cp <= 0x2fa1f);
    }

    private void wordPieces(String part, List<Long> ids) {
        int initial = ids.size();
        if (part.codePointCount(0, part.length()) <= 100) {
            for (int start = 0; start < part.length();) {
                int end = part.length();
                Integer id = null;
                while (start < end) {
                    String token = part.substring(start, end);
                    id = vocab.get(start == 0 ? token : "##" + token);
                    if (id != null) break;
                    end = part.offsetByCodePoints(end, -1);
                }
                if (id == null) {
                    ids.subList(initial, ids.size()).clear();
                    ids.add((long) UNKNOWN);
                    return;
                }
                ids.add(id.longValue());
                start = end;
            }
        } else {
            ids.add((long) UNKNOWN);
        }
    }

    public Draft predict(String text) throws OrtException {
        List<Long> ids = new ArrayList<>();
        List<Integer> positions = new ArrayList<>(), starts = new ArrayList<>(), ends = new ArrayList<>();
        ids.add((long) CLS);
        Matcher matcher = WORD.matcher(text);
        while (matcher.find()) {
            int pos = ids.size();
            String word = matcher.group();
            if (word.length() > 4096) throw new IllegalArgumentException("Dictation too long");
            int start = 0;
            for (int i = 0; i < word.length();) {
                int cp = word.codePointAt(i);
                int next = i + Character.charCount(cp);
                if (separate(cp)) {
                    if (i > start) wordPieces(word.substring(start, i), ids);
                    wordPieces(word.substring(i, next), ids);
                    start = next;
                }
                i = next;
            }
            if (start < word.length()) {
                int cp = word.codePointAt(start);
                if (cp != 0xfffd && !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT) {
                    wordPieces(word.substring(start), ids);
                }
            }
            if (pos == ids.size()) continue;
            starts.add(matcher.start());
            ends.add(matcher.end());
            positions.add(pos);
            if (ids.size() >= MAX_TOKENS) throw new IllegalArgumentException("Dictation too long");
        }
        if (positions.isEmpty()) return new Draft();
        ids.add((long) SEP);
        long[] tokens = new long[ids.size()], mask = new long[ids.size()];
        for (int i = 0; i < tokens.length; i++) tokens[i] = ids.get(i);
        Arrays.fill(mask, 1);
        long[] shape = {1, tokens.length};
        try (OnnxTensor input = OnnxTensor.createTensor(environment, LongBuffer.wrap(tokens), shape);
             OnnxTensor attention = OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), shape)) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("input_ids", input);
            inputs.put("attention_mask", attention);
            try (OrtSession.Result result = session.run(inputs)) {
                float[][] logits = ((float[][][]) result.get(0).getValue())[0];
                int[] labels = new int[positions.size()];
                for (int i = 0; i < positions.size(); i++) {
                    float[] scores = logits[positions.get(i)];
                    int label = 0;
                    for (int j = 1; j < scores.length; j++) if (scores[j] > scores[label]) label = j;
                    labels[i] = label;
                }
                return assemble(text, starts, ends, labels);
            }
        }
    }

    static Draft assemble(String text, List<Integer> starts, List<Integer> ends, int[] labels) {
        Draft draft = new Draft();
        StringBuilder title = new StringBuilder(), previous = null;
        List<StringBuilder> items = new ArrayList<>();
        int last = -2;
        for (int i = 0; i < labels.length; i++) {
            int label = labels[i];
            if (label == 5) draft.review = true;
            if (label == 0 || label == 5) continue;
            StringBuilder field = title;
            if (label >= 3) {
                if (label == 3 || items.isEmpty()) items.add(new StringBuilder());
                field = items.get(items.size() - 1);
                // A dropped or separated "не" can reverse an action. Ask before inserting.
                // Use the original token positions so repeated words and cancelled items are distinct.
                if (i > 0 && (previous != field || last != i - 1)
                        && Character.isLetterOrDigit(text.codePointAt(starts.get(i)))) {
                    String prefix = text.substring(starts.get(i - 1), ends.get(i - 1));
                    if ("не".equalsIgnoreCase(prefix) || "без".equalsIgnoreCase(prefix)
                            || "ни".equalsIgnoreCase(prefix) || "нельзя".equalsIgnoreCase(prefix)
                            || "никогда".equalsIgnoreCase(prefix)) {
                        draft.detachedNegation = true;
                    }
                }
            }
            if (field.length() > 0) {
                if (field == previous && i == last + 1) field.append(text, ends.get(last), starts.get(i));
                else field.append(' ');
            }
            field.append(text, starts.get(i), ends.get(i));
            last = i;
            previous = field;
        }
        draft.title = title.toString();
        for (StringBuilder item : items) draft.items.add(item.toString());
        return draft;
    }

    @Override public void close() throws OrtException {
        session.close();
    }
}
