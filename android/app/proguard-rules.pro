# WorkManager resolves these constructors by name, including for previously queued work.
-keep,allowoptimization class pl.jankonkol.animevault.OutboxWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep,allowoptimization class pl.jankonkol.animevault.HubRefreshWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Kotlin serialization and Compose supply consumer rules. Crypto calls are direct.
-keep class pl.jankonkol.animevault.ui.DiscoveryNative { *; }
-keep class ai.onnxruntime.** { *; }
