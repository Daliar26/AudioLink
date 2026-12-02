# AudioLink

Android 10+ application for streaming captured playback audio from one Android phone to another over the same Wi-Fi network or hotspot.

## Build
GitHub Actions builds a debug APK on every push. Download it from Actions → latest workflow run → Artifacts.

## Use
1. Install the APK on both phones.
2. Connect both phones to the same Wi-Fi network or hotspot.
3. On the receiving phone, choose **ПРИЁМНИК**. Find its local IP address in Wi-Fi settings.
4. On the transmitting phone, enter that IP and choose **ПЕРЕДАТЧИК**.
5. Approve Android's audio-capture prompt.

Audio capture depends on the source app allowing playback capture. Apps using DRM or disabling capture cannot be streamed. Android may stop capture when its system projection permission is revoked.

Transport: PCM 16-bit, 48 kHz, stereo, TCP port 47821.
