# Jakarta Mail finds its providers (imap, smtp) by name through META-INF files and reflection.
-keep class org.eclipse.angus.mail.** { *; }
-keep class jakarta.mail.** { *; }
-keep class jakarta.activation.** { *; }
-keep class org.eclipse.angus.activation.** { *; }
-dontwarn org.eclipse.angus.**
-dontwarn jakarta.**
-dontwarn javax.naming.**
-dontwarn sun.net.spi.nameservice.**
-dontwarn org.xbill.DNS.**
-dontwarn com.sun.jna.**
-dontwarn lombok.**
-dontwarn org.slf4j.**

# Verschlüsselung und Signatur (card a43b03f3): Bouncy Castle finds its algorithms by name (reflection),
# PGPainless logs through slf4j (not shipped – it falls back to no logging).
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-keep class org.pgpainless.** { *; }
-dontwarn org.slf4j.**
-dontwarn javax.annotation.**
