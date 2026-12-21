# Keep ML Kit GenAI & Kotlinx Serialization classes
-keepattributes *Annotation*
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
