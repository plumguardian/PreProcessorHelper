package dev.obf

import com.android.tools.idea.gradle.project.sync.GradleSyncListenerWithRoot
import com.android.tools.idea.gradle.project.sync.GradleSyncState
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.externalSystem.task.TaskCallback
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.externalSystem.util.task.TaskExecutionSpec
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import org.gradle.tooling.GradleConnector
import org.gradle.tooling.model.GradleProject
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.plugins.gradle.util.GradleConstants
import java.io.File

@Service(Service.Level.PROJECT)
class VariantSyncListener(private val project: Project) : Disposable {
    private val logger =
        Logger.getInstance(VariantSyncListener::class.java)

    private data class VariantInfo(
        val gradlePath: String,
        val variantName: String
    )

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

    private fun detectPreProcessorProjects(rootProjectPath: String) {
        if (project.isDisposed) return

        val taskExists = try {
            GradleConnector.newConnector()
                .forProjectDirectory(File(rootProjectPath))
                .connect()
                .use { connection ->
                    val queue = ArrayDeque<GradleProject>()
                    queue.addFirst(connection.getModel(
                        GradleProject::class.java
                    ))

                    while (queue.isNotEmpty()) {
                        val current = queue.removeFirst()

                        if (current.tasks.any {
                            it.name == "printPreProcessorProjects"
                        }) {
                            return@use true
                        }

                        queue.addAll(current.children)
                    }

                    false
                }
        } catch (e: Exception) {
            logger.warn("Could not inspect Gradle tasks", e)
            return
        }

        if (!taskExists) {
            logger.info("printPreProcessorProjects not found; skipping")
            return
        }

        val outputListener = PreProcessorOutputListener()

        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalProjectPath = rootProjectPath
            taskNames = mutableListOf("printPreProcessorProjects")
            externalSystemIdString = GradleConstants.SYSTEM_ID.id
        }

        val callback = object : TaskCallback {
            override fun onSuccess() {
                if (project.isDisposed) return

                val appliedPaths = outputListener.getProjects()

                logger.info("Detected PreProcessor projects: $appliedPaths")

                if (appliedPaths.isEmpty()) return

                processVariants(rootProjectPath, appliedPaths)
            }

            override fun onFailure() {}
        }

        val spec = TaskExecutionSpec.create()
            .withProject(project)
            .withSystemId(GradleConstants.SYSTEM_ID)
            .withExecutorId(DefaultRunExecutor.EXECUTOR_ID)
            .withSettings(settings)
            .withProgressExecutionMode(ProgressExecutionMode.IN_BACKGROUND_ASYNC)
            .withCallback(callback)
            .withListener(outputListener)
            .dontNavigateToError()
            .withActivateToolWindowBeforeRun(false)
            .withActivateToolWindowOnFailure(false)
            .build()

        ExternalSystemUtil.runTask(spec)
    }

    private fun processVariants(
        rootProjectPath: String,
        appliedPaths: Set<String>
    ) {
        ReadAction.nonBlocking(java.util.concurrent.Callable {
            if (project.isDisposed) return@Callable emptyList()

            val properties = PropertiesComponent.getInstance(project)

            ModuleManager.getInstance(project).modules.mapNotNull { module ->
                val gradlePath =
                    ExternalSystemApiUtil.getExternalProjectId(module)
                        ?: return@mapNotNull null

                if (gradlePath !in appliedPaths)
                    return@mapNotNull null

                val facet = AndroidFacet.getInstance(module)
                    ?: return@mapNotNull null

                val variantName =
                    facet.properties.SELECTED_BUILD_VARIANT
                        ?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null

                val key = PROPERTY_PREFIX + gradlePath

                if (variantName == properties.getValue(key))
                    return@mapNotNull null

                VariantInfo(gradlePath, variantName)
            }
        }).finishOnUiThread(ModalityState.any()) { variants ->
            if (!project.isDisposed && variants.isNotEmpty()) {
                executeVariantTasks(rootProjectPath, variants)
            }
        }.submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun executeVariantTasks(
        rootProjectPath: String,
        variants: List<VariantInfo>
    ) {
        if (project.isDisposed) return

        val taskNames = variants.map { info ->
            "${info.gradlePath}:applyPreprocess" +
                    "${info.variantName.replaceFirstChar { it.uppercase() }}Sources"
        }

        logger.info("Executing PreProcessor tasks: $taskNames")

        val settings = ExternalSystemTaskExecutionSettings().apply {
            externalProjectPath = rootProjectPath
            this.taskNames = taskNames.toMutableList()
            externalSystemIdString = GradleConstants.SYSTEM_ID.id
        }

        val callback = object : TaskCallback {
            override fun onSuccess() {
                if (project.isDisposed) return

                val properties = PropertiesComponent.getInstance(project)

                variants.forEach { info ->
                    properties.setValue(
                        PROPERTY_PREFIX + info.gradlePath,
                        info.variantName
                    )
                }

                logger.info("Successfully applied PreProcessor variants")
            }

            override fun onFailure() {
                logger.warn("Failed to execute PreProcessor variant tasks: $taskNames")
            }
        }

        val spec = TaskExecutionSpec.create()
            .withProject(project)
            .withSystemId(GradleConstants.SYSTEM_ID)
            .withExecutorId(DefaultRunExecutor.EXECUTOR_ID)
            .withSettings(settings)
            .withProgressExecutionMode(ProgressExecutionMode.IN_BACKGROUND_ASYNC)
            .withCallback(callback)
            .dontNavigateToError()
            .withActivateToolWindowBeforeRun(false)
            .withActivateToolWindowOnFailure(false)
            .build()

        ExternalSystemUtil.runTask(spec)
    }

    override fun dispose() {}

    companion object {
        private const val PROPERTY_PREFIX = "dev.tocraft.preprocessor.variant."
    }
}
