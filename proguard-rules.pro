# R8 rules for WristGit.

# Keep line numbers so crash traces stay readable, without exposing source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Preferences and relay settings persist enum constant names as stable keys.
-keepclassmembers enum dev.wristgit.** {
    *;
}

# Optional Markwon image decoders for SVG and GIF are not bundled; WristGit decodes
# bitmaps directly in MarkdownImageHandler, so these references are never called.
-dontwarn com.caverock.androidsvg.**
-dontwarn pl.droidsonroids.gif.**
