package org.bindx.chat.tools

/** Tool schema offered to the model on an inference turn. */
interface OfferedTool {
    val functionName: String
    val title: String
    val modelDescription: String
    val parametersJson: String
    val leavesPhone: Boolean
}

/** Runtime-defined tool offered alongside built-in [SpokeTool] definitions. */
data class DynamicTool(
    override val functionName: String,
    override val title: String,
    override val modelDescription: String,
    override val parametersJson: String,
    override val leavesPhone: Boolean = false,
) : OfferedTool
