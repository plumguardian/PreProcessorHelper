package dev.obf

import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import org.jetbrains.plugins.gradle.util.GradleConstants

class PreProcessorOutputListener : ExternalSystemTaskNotificationListener {
    private val output = StringBuilder()

    override fun onTaskOutput(
        id: ExternalSystemTaskId,
        text: String,
        outputType: ProcessOutputType
    ) {
        if (id.projectSystemId != GradleConstants.SYSTEM_ID) return
        if (outputType != ProcessOutputType.STDOUT) return

        synchronized(output) {
            output.append(text)
        }
    }

    @Suppress("unused")
    fun reset() {
        synchronized(output) {
            output.clear()
        }
    }

    fun getProjects(): Set<String> {
        return synchronized(output) {
            output.toString()
                .lines()
                .filter { it.startsWith("[PREPROCESSOR_PROJECT]") }
                .map { it.removePrefix("[PREPROCESSOR_PROJECT]").trim() }
                .filter { it.isNotBlank() }
                .toSet()
        }
    }
}
