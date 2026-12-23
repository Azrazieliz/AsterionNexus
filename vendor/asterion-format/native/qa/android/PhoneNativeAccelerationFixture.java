package org.asterion.runtime;

import android.content.Context;
import java.io.IOException;

/**
 * Test-APK source only. Never include in the production AAR. The authorized
 * instrumented host initializes its process memory grant and retains its
 * installed signing identity before invoking these real numerical routes.
 */
public final class PhoneNativeAccelerationFixture {
    private PhoneNativeAccelerationFixture() {}
    public static String run(Context context,String fixture,long memoryBytes,long work) throws IOException {
        NativeAcceleration.initialize(context);
        return run0(fixture,memoryBytes,work,context.getCacheDir().getCanonicalPath());
    }
    private static native String run0(String fixture,long memoryBytes,long work,String privateRoot) throws IOException;
}
