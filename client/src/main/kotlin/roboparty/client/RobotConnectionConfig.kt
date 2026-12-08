package roboparty.client

data class RobotConnectionConfig(
    val host: String,
    val port: Int = 9000,
    val deviceName: String = "RoboParty Android",
    val serviceToken: String? = null,
) {
    init {
        require(host.isNotBlank()) { "host is required" }
        require(port in 1..65535) { "port must be between 1 and 65535" }
    }

    val httpBase: String get() = "https://$host:$port"

    val wsUrl: String get() = "wss://$host:$port/ws-json"
}

data class PairedRobot(
    val host: String,
    val port: Int,
    val serial: String?,
    val softwareSn: String?,
    val tlsSpkiSha256: String,
    val deviceSpkiSha256: String?,
    val appKeyId: String,
    val replaced: List<String>,
)
