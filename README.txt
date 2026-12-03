PearGram default launcher icon patch.

Copy the TMessagesProj folder from this archive into the repository root, replacing
files when prompted. This patch targets the actual default icon resources named
by the Standalone manifest: @mipmap/ic_launcher, @mipmap/ic_launcher_round, and
@mipmap/ic_launcher_foreground. The adaptive XML already points at the foreground
and @color/ic_launcher_background.

The repository's main app label resource AppName is already PearGram; this pack
only updates the default launcher icon and its background. Other alternate icon
choices and visible OwpenGram copy are not changed. Build and install a test APK
before publishing.
