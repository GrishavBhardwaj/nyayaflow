package nyayaflow;

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Turns words, English or Hindi, into numbers that sit close together when the meaning is close. Runs here; nothing is sent out. */
@Component
class Embedder implements AutoCloseable {
    private final HuggingFaceTokenizer tokenizer;
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final OrtSession session;

    @Autowired Embedder(App.Settings settings) throws IOException, OrtException { this(settings.modelDir(), 2); }

    Embedder(Path folder, int threads) throws IOException, OrtException {
        tokenizer = HuggingFaceTokenizer.newInstance(folder.resolve("tokenizer.json"), Map.of("maxLength", "512", "truncation", "true", "padding", "false"));
        try (var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(threads);
            session = env.createSession(folder.resolve("model.onnx").toString(), options);
        }
    }

    // This model was trained with these two prefixes, so they are part of the input.
    float[] query(String text) { return embed("query: " + text); }
    float[] passage(String text) { return embed("passage: " + text); }

    private float[] embed(String text) {
        var e = tokenizer.encode(text);
        long[] ids = e.getIds(), mask = e.getAttentionMask();
        long[] shape = {1, ids.length};
        Map<String, OnnxTensor> in = new HashMap<>();
        try {
            in.put("input_ids", OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape));
            in.put("attention_mask", OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape));
            if (session.getInputNames().contains("token_type_ids")) in.put("token_type_ids", OnnxTensor.createTensor(env, LongBuffer.wrap(new long[ids.length]), shape));
            try (var out = session.run(in)) {
                float[][] words = ((float[][][]) out.get(0).getValue())[0];
                float[] sum = new float[words[0].length];
                for (float[] w : words) for (int i = 0; i < sum.length; i++) sum[i] += w[i];
                double length = 0;
                for (float s : sum) length += (double) s * s;
                for (int i = 0; i < sum.length; i++) sum[i] /= (float) Math.sqrt(length);
                return sum;
            }
        } catch (OrtException x) { throw new IllegalStateException("The search model failed", x); }
        finally { in.values().forEach(OnnxTensor::close); }
    }

    @Override public void close() throws OrtException { session.close(); tokenizer.close(); }
}
