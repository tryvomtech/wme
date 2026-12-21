# Media3 ships its own consumer rules. Nothing extra needed for now.
# FFmpeg decoder is loaded by reflection from DefaultRenderersFactory.
-keep class androidx.media3.decoder.ffmpeg.** { *; }

# Named only in AndroidManifest.xml meta-data, so R8 cannot see that it is used.
-keep class com.wme.player.CastOptionsProvider { *; }
