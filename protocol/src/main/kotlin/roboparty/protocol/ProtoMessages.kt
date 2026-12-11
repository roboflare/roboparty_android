package roboparty.protocol

import roboparty.v1.ButtonEvent
import roboparty.v1.ButtonState
import roboparty.v1.ControlFrame
import roboparty.v1.Envelope
import roboparty.v1.Header
import roboparty.v1.Joystick
import roboparty.v1.PolicyCommand
import roboparty.v1.ResetCommand
import roboparty.v1.SkillAction
import roboparty.v1.Button as WireButton

/**
 * Builds the binary Envelope frames accepted by rp_server's `/ws` endpoint.
 * One Envelope is sent per WebSocket binary frame; there is no extra framing.
 */
object ProtoMessages {
    private val gameButtons = mapOf(
        GameButton.A to WireButton.BUTTON_A,
        GameButton.B to WireButton.BUTTON_B,
        GameButton.X to WireButton.BUTTON_X,
        GameButton.Y to WireButton.BUTTON_Y,
        GameButton.LB to WireButton.BUTTON_LB,
        GameButton.RB to WireButton.BUTTON_RB,
        GameButton.LT to WireButton.BUTTON_LTB,
        GameButton.RT to WireButton.BUTTON_RTB,
        GameButton.DPAD_UP to WireButton.BUTTON_DU,
        GameButton.DPAD_DOWN to WireButton.BUTTON_DD,
        GameButton.DPAD_LEFT to WireButton.BUTTON_DL,
        GameButton.DPAD_RIGHT to WireButton.BUTTON_DR,
    )

    private val protoButtons = mapOf(
        ProtoButton.LS to WireButton.BUTTON_LS,
        ProtoButton.RS to WireButton.BUTTON_RS,
        ProtoButton.START to WireButton.BUTTON_START,
        ProtoButton.SELECT to WireButton.BUTTON_SELECT,
        ProtoButton.MODE to WireButton.BUTTON_MODE,
    )

    private val axes = listOf(
        roboparty.v1.Axis.AXIS_LX to { input: ControlInput -> Controls.axis(input, Axis.LEFT_X) },
        roboparty.v1.Axis.AXIS_LY to { input: ControlInput -> Controls.axis(input, Axis.LEFT_Y) },
        roboparty.v1.Axis.AXIS_RX to { input: ControlInput -> Controls.axis(input, Axis.RIGHT_X) },
        roboparty.v1.Axis.AXIS_RY to { input: ControlInput -> Controls.axis(input, Axis.RIGHT_Y) },
        roboparty.v1.Axis.AXIS_LT to { input: ControlInput -> Controls.axis(input, Axis.LEFT_TRIGGER) },
        roboparty.v1.Axis.AXIS_RT to { input: ControlInput -> Controls.axis(input, Axis.RIGHT_TRIGGER) },
    )

    fun control(input: ControlInput, sequence: Int, deviceId: String, nowMs: Long): ByteArray =
        encode(
            header(sequence, deviceId, nowMs),
            control = ControlFrame(
                axes = axes.map { (axis, value) -> Joystick(axis = axis, value_ = value(input)) },
                buttons = gameButtons.entries.mapIndexed { index, (button, wire) ->
                    ButtonEvent(
                        button = wire,
                        state = state(input.buttons.contains(button)),
                        id = index,
                    )
                } + protoButtons.entries.mapIndexed { index, (button, wire) ->
                    ButtonEvent(
                        button = wire,
                        state = state(input.protoButtons.contains(button)),
                        id = gameButtons.size + index,
                    )
                },
            ),
        )

    fun policy(name: String, start: Boolean, sequence: Int, deviceId: String, nowMs: Long): ByteArray =
        encode(
            header(sequence, deviceId, nowMs),
            policyCommand = PolicyCommand(
                name = name,
                action = if (start) PolicyCommand.Action.ACTION_START else PolicyCommand.Action.ACTION_STOP,
            ),
        )

    fun reset(token: String, sequence: Int, deviceId: String, nowMs: Long): ByteArray =
        encode(header(sequence, deviceId, nowMs), reset = ResetCommand(token = token))

    fun skill(
        actionId: String,
        requestId: String,
        sequence: Int,
        deviceId: String,
        nowMs: Long,
    ): ByteArray = encode(
        header(sequence, deviceId, nowMs),
        skillAction = SkillAction(action_id = actionId, request_id = requestId, sequence = sequence),
    )

    private fun header(sequence: Int, deviceId: String, nowMs: Long) = Header(
        timestamp_ms = nowMs,
        sequence = sequence,
        device_id = deviceId,
    )

    private fun state(pressed: Boolean): ButtonState =
        if (pressed) ButtonState.BUTTON_STATE_DOWN else ButtonState.BUTTON_STATE_UP

    private fun encode(
        header: Header,
        control: ControlFrame? = null,
        policyCommand: PolicyCommand? = null,
        reset: ResetCommand? = null,
        skillAction: SkillAction? = null,
    ): ByteArray = Envelope.ADAPTER.encode(
        Envelope(
            header_ = header,
            control = control,
            policy_command = policyCommand,
            reset = reset,
            skill_action = skillAction,
        ),
    )
}
