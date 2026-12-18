# Keep Chaquopy Python bridge & Android system services intact
-keep class ir.zpir.swarmagent.AndroidNativeBridge { *; }
-keep class ir.zpir.swarmagent.PythonLogSink { *; }
-keep class ir.zpir.swarmagent.SwarmAccessibilityService { *; }
-keep class ir.zpir.swarmagent.SwarmNotificationListenerService { *; }
-keep class ir.zpir.swarmagent.SmsReceiver { *; }
-keep class ir.zpir.swarmagent.ProjectManager { *; }
-keep class ir.zpir.swarmagent.VoicePlayerHelper { *; }
