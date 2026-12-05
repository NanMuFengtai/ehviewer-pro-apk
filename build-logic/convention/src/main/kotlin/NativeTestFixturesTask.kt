import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RelativePath
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

abstract class NativeTestFixturesTask : DefaultTask() {
    @get:Input abstract val baseline: Property<String>

    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @get:Inject abstract val execOperations: ExecOperations

    @get:Inject abstract val fileSystemOperations: FileSystemOperations

    @get:Inject abstract val archiveOperations: ArchiveOperations

    @TaskAction
    fun restore() {
        val archive = temporaryDir.resolve("fixtures.tar")
        val result = execOperations.exec {
            workingDir(outputDirectory.get().asFile.parentFile)
            commandLine("git", "archive", "--format=tar", "--output=${archive.absolutePath}", baseline.get(), "native/test-fixtures")
            isIgnoreExitValue = true
        }
        if (result.exitValue != 0) {
            // 本仓库历史里没有这个基线提交（旧仓库的 native/test-fixtures 从未迁过来），
            // 依赖这些夹具的 Rust 用例已标 ignore；设备测试不需要它们，给空目录继续跑。
            logger.warn("native test fixtures baseline ${baseline.get()} is unavailable; device tests run without fixtures")
            fileSystemOperations.delete { delete(outputDirectory) }
            outputDirectory.get().asFile.mkdirs()
            return
        }
        fileSystemOperations.sync {
            from(archiveOperations.tarTree(archive))
            include("native/test-fixtures/**")
            eachFile { relativePath = RelativePath(true, *relativePath.segments.drop(2).toTypedArray()) }
            includeEmptyDirs = false
            into(outputDirectory)
        }
    }
}
