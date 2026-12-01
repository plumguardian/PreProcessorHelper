package dev.obf

import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationListener
import com.intellij.openapi.externalSystem.service.notification.ExternalSystemProgressNotificationManager
import org.jetbrains.plugins.gradle.util.GradleConstants

class PreProcessorOutputListener {
    private val output = StringBuilder()

    private val manager =
        ExternalSystemProgressNotificationManager.getInstance()

    private val listener = object : ExternalSystemTaskNotificationListener {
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
    }

    fun start() {
        synchronized(output) {
            output.clear()
        }

        manager.addNotificationListener(listener)
    }

    fun stop(): Set<String> {
        manager.removeNotificationListener(listener)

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
