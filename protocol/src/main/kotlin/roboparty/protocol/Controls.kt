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

data class ControlInput(
    val leftStickX: Float = 0f,
    val leftStickY: Float = 0f,
    val rightStickX: Float = 0f,
    val rightStickY: Float = 0f,
    val leftTrigger: Float = 0f,
    val rightTrigger: Float = 0f,
    val buttons: Set<GameButton> = emptySet(),
)

object Controls {
    val neutral: ControlInput = ControlInput()

    fun clamp(value: Float, low: Float = -1f, high: Float = 1f): Float = when {
        value.isNaN() -> 0f
        value < low -> low
        value > high -> high
        else -> value
    }

    fun clampTrigger(value: Float): Float = clamp(value, -1f, 0f)

    fun axis(input: ControlInput, axis: Axis): Float = clamp(
        when (axis) {
            Axis.LEFT_X -> input.leftStickX
            Axis.LEFT_Y -> input.leftStickY
            Axis.RIGHT_X -> input.rightStickX
            Axis.RIGHT_Y -> input.rightStickY
            Axis.LEFT_TRIGGER -> clampTrigger(input.leftTrigger)
            Axis.RIGHT_TRIGGER -> clampTrigger(input.rightTrigger)
        }
    )

    /** Direction values mirror the CLI: the inference node consumes RX/RY. */
    fun directionAxes(direction: Direction, speed: Float = 1f): Pair<Float, Float> {
        val value = clamp(speed)
        return when (direction) {
            Direction.FORWARD -> 0f to -value
            Direction.BACK -> 0f to value
            Direction.LEFT -> -value to 0f
            Direction.RIGHT -> value to 0f
            Direction.STOP -> 0f to 0f
        }
    }
}
