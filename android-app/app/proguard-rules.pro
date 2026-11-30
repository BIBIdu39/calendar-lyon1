# WorkManager resolves persisted workers by class name.
-keep class com.lyon1.calendar.sync.LaDouappSyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Jakarta Mail resolves these provider classes and handlers at runtime.
-keep class org.eclipse.angus.mail.imap.IMAPStore { public <init>(...); }
-keep class org.eclipse.angus.mail.imap.IMAPSSLStore { public <init>(...); }
-keep class org.eclipse.angus.mail.smtp.SMTPTransport { public <init>(...); }
-keep class org.eclipse.angus.mail.smtp.SMTPSSLTransport { public <init>(...); }
-keep class org.eclipse.angus.mail.handlers.text_* { public <init>(); }
-keep class org.eclipse.angus.mail.handlers.multipart_mixed { public <init>(); }
-keep class org.eclipse.angus.mail.handlers.message_rfc822 { public <init>(); }

# Tink's static analysis annotations are optional at runtime. Angus's desktop SASL is
# unavailable on Android and unused by Douapp's IMAP login over TLS.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.security.auth.callback.NameCallback
-dontwarn javax.security.sasl.**

-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
