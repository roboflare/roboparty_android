package roboparty.protocol

import roboparty.v1.ButtonState
import roboparty.v1.Envelope
import roboparty.v1.PolicyCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProtoMessagesTest {
    private fun decode(bytes: ByteArray): Envelope = Envelope.ADAPTER.decode(bytes)

    @Test
    fun `both transports are available`() {
        assertEquals(2, TransportKind.entries.size)
        assertEquals(TransportKind.JSON, TransportKind.valueOf("JSON"))
        assertEquals(TransportKind.PROTO, TransportKind.valueOf("PROTO"))
    }

    @Test
    fun `control frame carries normalised axes and every button state`() {
        val input = ControlInput(
            leftStickX = 2f,
            leftTrigger = -0.5f,
            buttons = setOf(GameButton.A, GameButton.DPAD_UP),
            protoButtons = setOf(ProtoButton.START, ProtoButton.LS),
        )

        val envelope = decode(ProtoMessages.control(input, 7, "device-1", 1234L))
        val control = envelope.control!!

        assertEquals(1234L, envelope.header_!!.timestamp_ms)
        assertEquals(7, envelope.header_!!.sequence)
        assertEquals("device-1", envelope.header_!!.device_id)
        assertEquals(6, control.axes.size)
        assertEquals(1f, control.axes[0].value_)
        assertEquals(-0.5f, control.axes[4].value_)
        assertEquals(17, control.buttons.size)
        assertEquals(ButtonState.BUTTON_STATE_DOWN, control.buttons[0].state)
        assertEquals(ButtonState.BUTTON_STATE_DOWN, control.buttons[8].state)
        assertEquals(ButtonState.BUTTON_STATE_DOWN, control.buttons[12].state)
        assertEquals(ButtonState.BUTTON_STATE_DOWN, control.buttons[14].state)
        assertEquals(ButtonState.BUTTON_STATE_UP, control.buttons[15].state)
        assertEquals(ButtonState.BUTTON_STATE_UP, control.buttons[1].state)
        assertTrue(control.buttons.all { it.id == control.buttons.indexOf(it) })
    }

    @Test
    fun `policy reset and skill use the exact envelope fields`() {
        val started = decode(ProtoMessages.policy("walk", true, 8, "device-1", 9L))
        assertEquals(PolicyCommand.Action.ACTION_START, started.policy_command!!.action)
        assertEquals("walk", started.policy_command!!.name)

        val stopped = decode(ProtoMessages.policy("walk", false, 9, "device-1", 10L))
        assertEquals(PolicyCommand.Action.ACTION_STOP, stopped.policy_command!!.action)

        val reset = decode(ProtoMessages.reset("service-token", 10, "device-1", 11L))
        assertEquals("service-token", reset.reset!!.token)

        val skill = decode(ProtoMessages.skill("wave", "req-1", 11, "device-1", 12L))
        assertEquals("wave", skill.skill_action!!.action_id)
        assertEquals("req-1", skill.skill_action!!.request_id)
        assertEquals(11, skill.skill_action!!.sequence)
    }
}
