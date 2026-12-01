package dev.obf

import com.android.tools.idea.gradle.project.sync.GradleSyncListenerWithRoot
import com.android.tools.idea.gradle.project.sync.GradleSyncState
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.task.TaskCallback
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.plugins.gradle.util.GradleConstants

@Service(Service.Level.PROJECT)
class VariantSyncListener(private val project: Project) : Disposable {
    init {
        GradleSyncState.getInstance(project).subscribe(
            project,
            object : GradleSyncListenerWithRoot {
                override fun syncSucceeded(
                    project: Project,
                    rootProjectPath: String
                ) {
                    detectPreProcessorProjects(rootProjectPath)
                }
            },
            this
        )
    }

    private val logger = Logger.getInstance(VariantSyncListener::class.java)

    private fun detectPreProcessorProjects(rootProjectPath: String) {
        val outputListener = PreProcessorOutputListener()

        outputListener.start()

        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalProjectPath = rootProjectPath
            taskNames = mutableListOf("printPreProcessorProjects")
            externalSystemIdString = GradleConstants.SYSTEM_ID.id
        }

        ExternalSystemUtil.runTask(
            settings,
            DefaultRunExecutor.EXECUTOR_ID,
            project,
            GradleConstants.SYSTEM_ID,
            object : TaskCallback {
                override fun onSuccess() {
                    val appliedPaths = outputListener.stop()

                    if (project.isDisposed) return

                    logger.info("Detected PreProcessor projects: $appliedPaths")

                    processVariants(rootProjectPath, appliedPaths)
                }

                override fun onFailure() {
                    outputListener.stop()
                    logger.warn("Failed to detect PreProcessor projects")
                }
            },
            ProgressExecutionMode.IN_BACKGROUND_ASYNC,
            false
        )
    }

    private fun processVariants(
        rootProjectPath: String,
        appliedPaths: Set<String>
    ) {
        val properties = PropertiesComponent.getInstance(project)

        for (module in ModuleManager.getInstance(project).modules) {
            val gradlePath = ExternalSystemApiUtil.getExternalProjectId(
                module
            ) ?: continue

            if (gradlePath !in appliedPaths) continue

            val facet = AndroidFacet.getInstance(module) ?: continue

            val variantName =
                facet.properties.SELECTED_BUILD_VARIANT ?: continue

            if (variantName.isBlank()) continue

            val key = PROPERTY_PREFIX + gradlePath
            val previousVariant = properties.getValue(key)

            if (variantName == previousVariant) continue

            val taskName =
                "${gradlePath}:applyPreprocess" +
                        "${variantName.replaceFirstChar { it.uppercase() }}Sources"

            val settings = ExternalSystemTaskExecutionSettings().apply {
                externalProjectPath = rootProjectPath
                taskNames = mutableListOf(taskName)
                externalSystemIdString = GradleConstants.SYSTEM_ID.id
            }

            ExternalSystemUtil.runTask(
                settings,
                DefaultRunExecutor.EXECUTOR_ID,
                project,
                GradleConstants.SYSTEM_ID,
                object : TaskCallback {
                    override fun onSuccess() {
                        if (!project.isDisposed) {
                            properties.setValue(key, variantName)
                        }
                    }

                    override fun onFailure() {
                        logger.warn("Failed to execute $taskName")
                    }
                },
                ProgressExecutionMode.IN_BACKGROUND_ASYNC,
                false
            )
        }
    }

    override fun dispose() {}

    companion object {
        private const val PROPERTY_PREFIX = "dev.tocraft.preprocessor.variant."
    }
}
