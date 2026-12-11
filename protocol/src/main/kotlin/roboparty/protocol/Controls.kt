package roboparty.protocol

enum class Axis(val jsonKey: String) {
    LEFT_X("left_stick_x"),
    LEFT_Y("left_stick_y"),
    RIGHT_X("right_stick_x"),
    RIGHT_Y("right_stick_y"),
    LEFT_TRIGGER("lt"),
    RIGHT_TRIGGER("rt"),
}

enum class GameButton(val jsonKey: String) {
    A("btn_a"),
    B("btn_b"),
    X("btn_x"),
    Y("btn_y"),
    LB("btn_lb"),
    RB("btn_rb"),
    LT("btn_lt"),
    RT("btn_rt"),
    DPAD_UP("dpad_up"),
    DPAD_DOWN("dpad_down"),
    DPAD_LEFT("dpad_left"),
    DPAD_RIGHT("dpad_right"),
}

enum class Direction {
    FORWARD, BACK, LEFT, RIGHT, STOP
}

/** Buttons that only exist on the protobuf transport; JSON silently drops them. */
enum class ProtoButton {
    LS, RS, START, SELECT, MODE,
}

data class ControlInput(
    val leftStickX: Float = 0f,
    val leftStickY: Float = 0f,
    val rightStickX: Float = 0f,
    val rightStickY: Float = 0f,
    val leftTrigger: Float = 0f,
    val rightTrigger: Float = 0f,
    val buttons: Set<GameButton> = emptySet(),
    val protoButtons: Set<ProtoButton> = emptySet(),
)

object Controls {
    val neutral: ControlInput = ControlInput()

    private val axisValues: Map<Axis, (ControlInput) -> Float> = mapOf(
        Axis.LEFT_X to { it.leftStickX },
        Axis.LEFT_Y to { it.leftStickY },
        Axis.RIGHT_X to { it.rightStickX },
        Axis.RIGHT_Y to { it.rightStickY },
        Axis.LEFT_TRIGGER to { clampTrigger(it.leftTrigger) },
        Axis.RIGHT_TRIGGER to { clampTrigger(it.rightTrigger) },
    )

    private val directionVectors: Map<Direction, (Float) -> Pair<Float, Float>> = mapOf(
        Direction.FORWARD to { 0f to -it },
        Direction.BACK to { 0f to it },
        Direction.LEFT to { -it to 0f },
        Direction.RIGHT to { it to 0f },
        Direction.STOP to { 0f to 0f },
    )

    fun clamp(value: Float, low: Float = -1f, high: Float = 1f): Float = when {
        value.isNaN() -> 0f
        value < low -> low
        value > high -> high
        else -> value
    }

    fun clampTrigger(value: Float): Float = clamp(value, -1f, 0f)

    fun axis(input: ControlInput, axis: Axis): Float = clamp(axisValues.getValue(axis)(input))

    /** Direction values mirror the CLI: the inference node consumes RX/RY. */
    fun directionAxes(direction: Direction, speed: Float = 1f): Pair<Float, Float> {
        val value = clamp(speed)
        return directionVectors.getValue(direction)(value)
    }
}
