package com.dot.gigaime;

public final class ModelSpec {
    private ModelSpec() {}
    public static final int RATE = 16000;
    public static final int MEL_BINS = 64;
    public static final int MAX_SECONDS = 60;
    public static final String BASE = "https://huggingface.co/ai-babai/gigaam-v4-onnx/resolve/d39e2a200f596315acef7003d246b65a73e9a327/ctc-e2e/";
    public static final String MODEL = "model.int8.onnx", TOKENS = "tokens.txt";
    public static final String MODEL_SHA = "0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462";
    public static final String TOKENS_SHA = "c6a37fab667d53c37e66835c90083808daa116c3993c5e93ce518b5a3896de6e";
}
