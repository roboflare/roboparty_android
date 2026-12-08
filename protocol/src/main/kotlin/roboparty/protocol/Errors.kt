package roboparty.protocol

sealed class RobopartyException(message: String, val code: String?) : Exception(message)

class AuthException(message: String, code: String? = null) : RobopartyException(message, code)

class LeaseBusyException(message: String) : RobopartyException(message, "CONTROL_BUSY")

class LeaseRequiredException(message: String) : RobopartyException(message, "LEASE_REQUIRED")

class StoppedException(message: String) : RobopartyException(message, "CONTROL_STOPPED")

class StopFailedException(message: String) : RobopartyException(message, "STOP_FAILED")

class TransportException(message: String, code: String? = null) : RobopartyException(message, code)

class ProtocolException(message: String) : RobopartyException(message, "PROTOCOL_VERSION")

object ServerErrors {
    fun from(code: String?, message: String?): RobopartyException {
        val detail = message?.takeIf { it.isNotBlank() } ?: "server error: $code"
        return when (code?.uppercase()) {
            "INVALID_TOKEN", "UNAUTHORIZED", "AUTH_FAILED" -> AuthException(detail, code)
            "CONTROL_BUSY", "LEASE_BUSY" -> LeaseBusyException(detail)
            "LEASE_REQUIRED" -> LeaseRequiredException(detail)
            "CONTROL_STOPPED", "STOPPED" -> StoppedException(detail)
            "STOP_FAILED" -> StopFailedException(detail)
            else -> TransportException(detail, code)
        }
    }

    fun fromLeaseStatus(status: String?): RobopartyException? = when (status?.uppercase()) {
        "BUSY", "CONTROL_BUSY" -> LeaseBusyException("another controller owns the robot")
        "STOPPED", "CONTROL_STOPPED" -> StoppedException("clear the software stop latch before acquiring control")
        else -> null
    }

    /**
     * Codes that mean "this command could not run", never "the session is broken".
     *
     * A robot answering `CONTROL_BUSY` is an everyday race, so the session must stay usable;
     * only transport, authentication and protocol-version failures are terminal.
     */
    fun isRecoverable(code: String?): Boolean =
        code != null && code.uppercase() in RECOVERABLE_ERROR_CODES

    private val RECOVERABLE_ERROR_CODES = setOf(
        "CONTROL_BUSY",
        "LEASE_BUSY",
        "LEASE_REQUIRED",
        "CONTROL_STOPPED",
        "STOPPED",
        "STOP_FAILED",
    )
}
