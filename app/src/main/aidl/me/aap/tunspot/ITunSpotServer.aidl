package me.aap.tunspot;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import me.aap.tunspot.ITunSpotCallback;

interface ITunSpotServer {
    ParcelFileDescriptor startSession(IBinder clientToken, int mtu, ITunSpotCallback callback);
    void stopSession();
    String getDiagnostics();
    int getClientCount();
    void ping();
}
