package roboparty.client

import roboparty.protocol.TransportKind

data class RobotConnectionConfig(
    val host: String,
    val port: Int = 9000,
    val deviceName: String = "RoboParty Android",
    val serviceToken: String? = null,
    val transport: TransportKind = TransportKind.JSON,
) {
    init {
        require(host.isNotBlank()) { "host is required" }
        require(port in 1..65535) { "port must be between 1 and 65535" }
    }

    val httpBase: String get() = "https://$host:$port"

    val wsUrl: String get() = "wss://$host:$port/ws-json"
    val wsProtoUrl: String get() = "wss://$host:$port/ws"

    companion object {
        const val PROTO_SUBPROTOCOL = "roboparty.v2.proto"
    }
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
