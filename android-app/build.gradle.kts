buildscript {
    // Security fixes for the AGP build classpath. These constraints do not modify APK dependencies.
    configurations.getByName("classpath").resolutionStrategy.eachDependency {
        val patched = when ("${requested.group}:${requested.name}") {
            "com.google.guava:guava" -> "33.8.0-jre"
            "com.google.protobuf:protobuf-java",
            "com.google.protobuf:protobuf-java-util" -> "3.25.9"
            "com.google.crypto.tink:tink" -> "1.15.0"
            "commons-io:commons-io" -> "2.22.0"
            "org.apache.commons:commons-compress" -> "1.28.0"
            "org.bitbucket.b_c:jose4j" -> "0.9.7"
            "org.bouncycastle:bcprov-jdk18on",
            "org.bouncycastle:bcpkix-jdk18on",
            "org.bouncycastle:bcutil-jdk18on" -> "1.87"
            "org.jdom:jdom2" -> "2.0.6.1"
            else -> if (requested.group == "io.netty" && requested.version?.startsWith("4.1.") == true) {
                "4.1.141.Final"
            } else null
        }
        if (patched != null) {
            useVersion(patched)
            because("Security updates for transitive Android build dependencies")
        }
    }
}

plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
}
