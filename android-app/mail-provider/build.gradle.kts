import java.nio.charset.StandardCharsets.ISO_8859_1
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    `java-library`
}

val angusVersion = "2.0.3"
val upstreamBinary by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
val upstreamSources by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    upstreamBinary("org.eclipse.angus:angus-mail:$angusVersion")
    upstreamSources("org.eclipse.angus:angus-mail:$angusVersion:sources")
    compileOnly(files(upstreamBinary))
    compileOnly("jakarta.mail:jakarta.mail-api:2.1.3")
    runtimeOnly("org.eclipse.angus:angus-activation:2.0.2")
}

val imapStore = "org/eclipse/angus/mail/imap/IMAPStore"
val imapProtocol = "org/eclipse/angus/mail/imap/protocol/IMAPProtocol"
val smtpTransport = "org/eclipse/angus/mail/smtp/SMTPTransport"
val replacedClasses = listOf(imapStore, imapProtocol, smtpTransport)
val removedClasses = listOf(
    "org/eclipse/angus/mail/auth/Ntlm.class",
    "org/eclipse/angus/mail/auth/MD4.class",
    "org/eclipse/angus/mail/smtp/DigestMD5.class"
)
val providerDescriptors = listOf(
    "META-INF/javamail.providers",
    "META-INF/javamail.default.providers",
    "META-INF/services/jakarta.mail.Provider"
)

fun verifySha256(file: File, expected: String) {
    val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        .joinToString("") { "%02x".format(it) }
    check(digest == expected) { "Unexpected Angus Mail artifact: ${file.name}" }
}

fun String.replaceOne(old: String, replacement: String): String {
    val first = indexOf(old)
    check(first >= 0 && first == lastIndexOf(old)) { "Angus Mail source changed near: $old" }
    return replaceRange(first, first + old.length, replacement)
}

fun String.removeDocumentedBlock(start: String, end: String): String {
    val from = lastIndexOf("    /**", indexOf(start))
    val to = lastIndexOf("    /**", indexOf(end))
    check(from >= 0 && to > from) { "Angus Mail source blocks changed: $start / $end" }
    return removeRange(from, to)
}

val generated = layout.buildDirectory.dir("generated/angus")
val prepareAngus by tasks.registering {
    inputs.files(upstreamBinary, upstreamSources)
    outputs.dir(generated)

    doLast {
        val binary = upstreamBinary.singleFile
        val sources = upstreamSources.singleFile
        verifySha256(binary, "6b5b6fc2ba633c53733d829c56cae51d343fb1eadee3e17b8eea01a49edc72d3")
        verifySha256(sources, "5874736dbc5adbc79b8750cfd76a6e79818fae6f1d098fa7cd52914293b7fcce")
        val output = generated.get().asFile

        ZipFile(sources).use { zip ->
            fun patch(name: String, transform: (String) -> String) {
                val path = "$name.java"
                val source = zip.getInputStream(zip.getEntry(path)).bufferedReader().use { it.readText() }
                    .replace("\r\n", "\n")
                output.resolve("java/$path").apply {
                    parentFile.mkdirs()
                    writeText(transform(source))
                }
            }

            patch(imapStore) {
                it.replaceOne("PLAIN LOGIN NTLM XOAUTH2", "PLAIN LOGIN XOAUTH2")
                    .replaceOne(
                        "            else if (m.equals(\"NTLM\"))\n                p.authntlm(authzid, user, password);\n",
                        ""
                    )
            }
            patch(imapProtocol) {
                it.replaceOne("import org.eclipse.angus.mail.auth.Ntlm;\n", "")
                    .removeDocumentedBlock("public synchronized void authntlm", "public synchronized void authoauth2")
            }
            patch(smtpTransport) {
                it.replaceOne("import org.eclipse.angus.mail.auth.Ntlm;\n", "")
                    .replaceOne("                new DigestMD5Authenticator(),\n                new NtlmAuthenticator(),\n", "")
                    .removeDocumentedBlock("private class DigestMD5Authenticator", "private class OAuth2Authenticator")
            }
        }

        // POP3 is unused by Douapp and includes another implementation of NTLM.
        ZipFile(binary).use { zip ->
            for (name in providerDescriptors) {
                val providers = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readLines() }
                output.resolve("resources/$name").apply {
                    parentFile.mkdirs()
                    writeText(providers.filterNot { ".pop3." in it }.joinToString("\n", postfix = "\n"))
                }
            }
        }
    }
}

sourceSets.main {
    java.srcDir(generated.map { it.dir("java") })
    resources.srcDir(generated.map { it.dir("resources") })
}
tasks.compileJava {
    dependsOn(prepareAngus)
    options.encoding = "UTF-8"
    options.release.set(11)
    options.debugOptions.debugLevel = "source,lines"
}
tasks.processResources {
    dependsOn(prepareAngus)
}

tasks.jar {
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from({ zipTree(upstreamBinary.singleFile) }) {
        exclude("META-INF/MANIFEST.MF", "module-info.class", "org/eclipse/angus/mail/pop3/**")
        exclude(removedClasses + providerDescriptors)
        exclude { entry ->
            replacedClasses.any { entry.path == "$it.class" || entry.path.startsWith("$it\$") }
        }
    }

    doLast {
        val removedReferences = listOf(
            "org/eclipse/angus/mail/auth/Ntlm", "org/eclipse/angus/mail/auth/MD4",
            "org/eclipse/angus/mail/smtp/DigestMD5", "SMTPTransport\$NtlmAuthenticator",
            "SMTPTransport\$DigestMD5Authenticator", "AUTHENTICATE NTLM"
        )
        ZipFile(archiveFile.get().asFile).use { jar ->
            for (entry in jar.entries().asSequence().filter { it.name.endsWith(".class") }) {
                val bytecode = jar.getInputStream(entry).use { it.readBytes().toString(ISO_8859_1) }
                check(removedReferences.none { it in bytecode }) { "Obsolete mail authentication in ${entry.name}" }
            }
        }
    }
}
