package com.dot.gigaime;

import com.k2fsa.sherpa.onnx.*;
import java.io.File;

public final class GigaEngine implements AutoCloseable {
    private final OfflineRecognizer recognizer;
    public GigaEngine(File directory) {
        var features = FeatureConfig.builder().setSampleRate(ModelSpec.RATE)
            .setFeatureDim(ModelSpec.MEL_BINS).setDither(0).build();
        var ctc = OfflineNemoEncDecCtcModelConfig.builder()
            .setModel(new File(directory, ModelSpec.MODEL).getAbsolutePath()).build();
        var model = OfflineModelConfig.builder().setNemo(ctc)
            .setTokens(new File(directory, ModelSpec.TOKENS).getAbsolutePath())
            .setNumThreads(Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors())))
            .setProvider("cpu").setDebug(false).build();
        recognizer = new OfflineRecognizer(OfflineRecognizerConfig.builder()
            .setFeatureConfig(features).setOfflineModelConfig(model).build());
    }

    public String decode(float[] samples) {
        OfflineStream stream = recognizer.createStream();
        try {
            stream.acceptWaveform(samples, ModelSpec.RATE);
            recognizer.decode(stream);
            return recognizer.getResult(stream).getText().trim();
        } finally {
            stream.release();
        }
    }

    @Override public void close() { recognizer.release(); }
}
