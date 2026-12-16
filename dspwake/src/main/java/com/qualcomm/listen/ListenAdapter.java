package com.qualcomm.listen;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;
import java.util.function.IntSupplier;

/** Qualcomm ships both JNI naming conventions. ABI alone does not identify the symbol set. */
public final class ListenAdapter {
    private ListenAdapter() {}

    // A native status (including a rejection) is final. Only try the older name on a link error.
    static int call(IntSupplier current, IntSupplier legacy) {
        try {
            return current.getAsInt();
        } catch (UnsatisfiedLinkError missing) {
            try {
                return legacy.getAsInt();
            } catch (UnsatisfiedLinkError other) {
                missing.addSuppressed(other);
                throw missing;
            }
        }
    }

    public static int verifyUdkRecording(ByteBuffer language, ShortBuffer recording) {
        return call(() -> ListenSoundModel.nativeVerifyUdkRecording(language, recording),
                    () -> ListenSoundModel.verifyUdkRecording(language, recording));
    }

    public static int getUdkSmSize(String phrase, String user, ShortBuffer[] recordings, ByteBuffer language) {
        return call(() -> ListenSoundModel.nativeGetUdkSmSize(phrase, user, recordings, language),
                    () -> ListenSoundModel.getUdkSmSize(phrase, user, recordings, language));
    }

    public static int createUdkSm(String phrase, String user, ShortBuffer[] recordings, ByteBuffer language,
                                  ByteBuffer output, ListenTypes.ConfidenceData confidence) {
        return call(() -> ListenSoundModel.nativeCreateUdkSm(phrase, user, recordings.length, recordings, language, output, confidence),
                    () -> ListenSoundModel.createUdkSm(phrase, user, recordings.length, recordings, language, output, confidence));
    }
}
