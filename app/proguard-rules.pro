# R8 rules for the release and fixture builds.
# OkHttp, Coil, kotlinx.serialization, Compose and the Markdown renderer ship their own
# consumer rules; add a rule here only for a failure seen in a fixture run.

# Readable stack traces from a shrunk build without exposing source file names.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
