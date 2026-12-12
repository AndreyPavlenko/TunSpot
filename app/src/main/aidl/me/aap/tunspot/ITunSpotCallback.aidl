package me.aap.tunspot;

interface ITunSpotCallback {
    void onStateChanged(boolean hotspotActive, int clients, String message);
    void onFailClosed(String reason);
}
