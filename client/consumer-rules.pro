# The client is published as a prebuilt AAR; keep its public API and protocol models
# intact when a consuming app enables minification.
-keep class roboparty.client.** { *; }
-keep class roboparty.protocol.** { *; }
-dontwarn roboparty.client.**
