# R8 rules for the standard flavor's release and fixture builds, on top of proguard-rules.pro.

# ML Kit finds its Firebase component registrars by the class names its merged manifest declares
# and instantiates them through no-argument constructors, by reflection. The AARs ship no rules
# for that (language-id keeps only native method names), so without these R8 strips the
# constructors and every detection reads as "cannot tell". The names are ML Kit's own.
-keep class com.google.mlkit.nl.languageid.bundled.internal.ThickLanguageIdRegistrar { *; }
-keep class com.google.mlkit.nl.languageid.internal.LanguageIdRegistrar { *; }
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar { *; }
