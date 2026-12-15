package com.qualcomm.listen;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;

/**
 * Bindings to /system_ext/lib64/liblistenjni.qti.so (Qualcomm Snapdragon Voice Activation).
 * Signatures recovered from the library's JNI symbols and disassembly (register usage).
 */
public class ListenSoundModel {
    public static native int nativeVerifyUdkRecording(ByteBuffer languageModel, ShortBuffer userRecording);
    public static native int nativeGetUdkSmSize(String keyPhrase, String userName, ShortBuffer[] userRecordings, ByteBuffer languageModel);
    public static native int nativeCreateUdkSm(String keyPhrase, String userName, int numUserRecordings, ShortBuffer[] userRecordings,
                                               ByteBuffer languageModel, ByteBuffer userDefinedSoundModel, ListenTypes.ConfidenceData confidenceData);
}
