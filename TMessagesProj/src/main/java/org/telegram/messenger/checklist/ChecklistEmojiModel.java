package org.telegram.messenger.checklist;

import org.telegram.messenger.EmojiData;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/** Local character classifier for completed checklist items. Class zero means leave the item alone. */
public final class ChecklistEmojiModel implements AutoCloseable {
    private static final String ALPHABET = " абвгдежзийклмнопрстуфхцчшщъыьэюяabcdefghijklmnopqrstuvwxyz0123456789";
    private static final int WIDTH = 72;
    private static final float MIN_SCORE = .92f;
    private final List<String> labels = new ArrayList<>();
    private final OrtEnvironment environment;
    private final OrtSession session;

    public ChecklistEmojiModel(byte[] graph, InputStream classes) throws IOException, OrtException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(classes, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) labels.add(line);
        }
        if (labels.size() < 2 || !"-".equals(labels.get(0))) throw new IOException("Invalid emoji labels");
        environment = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(2);
            session = environment.createSession(graph, options);
        }
    }

    private static boolean emoji(int cp) {
        return cp >= 0x1f000 && cp <= 0x1faff || cp == 0x20e3 || cp == 0xfe0f
            || (cp == 0xa9 || cp == 0xae || cp >= 0x203c && cp <= 0x3299) && EmojiData.dataCharsMap.containsKey((char) cp);
    }

    /** Generated prefixes are one symbol with an optional presentation selector. */
    public static boolean isMarker(String word) {
        if (word.isEmpty()) return false;
        int cp = word.codePointAt(0);
        int n = Character.charCount(cp);
        return emoji(cp) && (word.length() == n || word.length() == n + 1 && word.charAt(n) == '\ufe0f');
    }

    // One-based IDs, leading/trailing space, right padding with zeros. Never classify a partial item.
    static long[] encode(String item) {
        String text = item.toLowerCase(Locale.ROOT).replace('ё', 'е');
        long[] input = new long[WIDTH];
        int n = 0;
        input[n++] = 1;
        boolean letters = false;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (emoji(cp)) return null;
            int id = ALPHABET.indexOf(cp) + 1;
            if (Character.isLetter(cp)) {
                if (id == 0) return null;
                letters = true;
            }
            if (id <= 1) {
                if (input[n - 1] == 1) continue;
                id = 1;
            }
            if (n == WIDTH) return null;
            input[n++] = id;
        }
        if (!letters || n == WIDTH && input[n - 1] != 1) return null;
        if (input[n - 1] != 1) input[n] = 1;
        return input;
    }

    static String prefix(String item, int limit, List<String> labels, float[] scores) {
        if (scores.length != labels.size()) return item;
        int best = 0;
        for (int i = 1; i < scores.length; i++) {
            if (scores[i] > scores[best]) best = i;
        }
        if (best == 0 || !(scores[best] >= MIN_SCORE)) return item;
        String marker = labels.get(best);
        if (!isMarker(marker) || item.length() + marker.length() + 1 > limit) return item;
        return marker + " " + item;
    }

    public List<String> decorate(List<String> items, int limit) throws OrtException {
        List<long[]> batch = new ArrayList<>();
        List<Integer> positions = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            String item = items.get(i);
            if (item.length() + 2 > limit) continue;
            long[] input = encode(item);
            if (input == null) continue;
            batch.add(input);
            positions.add(i);
        }
        if (batch.isEmpty()) return items;
        List<String> decorated = new ArrayList<>(items);
        try (OnnxTensor input = OnnxTensor.createTensor(environment, batch.toArray(new long[0][]));
             OrtSession.Result result = session.run(Collections.singletonMap("characters", input))) {
            float[][] scores = (float[][]) result.get(0).getValue();
            for (int row = 0; row < scores.length; row++) {
                int i = positions.get(row);
                decorated.set(i, prefix(items.get(i), limit, labels, scores[row]));
            }
        }
        return decorated;
    }

    @Override public void close() throws OrtException {
        session.close();
    }
}
