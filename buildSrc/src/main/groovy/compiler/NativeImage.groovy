package compiler

import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.TaskAction

class NativeImageTask extends DefaultTask {
  enum Option {
    STATIC('--static'),
    MUSL('--libc=musl'),
    LINK_BUILD('--link-at-build-time'),
    G1GC('--gc=G1'),
    CPU('-march=native'),
    PGO('--pgo')
    final String arg
    private Option(String s) { this.arg = s }
  }

  static final List EXECUTABLE = ['native-image']

  @Input
  List parameters = [Option.STATIC, Option.MUSL]

  @Input
  Integer minHeap = 1
  @Input
  Integer maxHeap = 32
  @Input
  Integer maxNew = 32

  private final RegularFileProperty shadowJarArchive
  private final Property<String> executableBaseName
  private final DirectoryProperty nativeWorkDir

  @Inject
  NativeImageTask(ObjectFactory objects) {
    shadowJarArchive = objects.fileProperty()
    executableBaseName = objects.property(String)
    nativeWorkDir = objects.directoryProperty()
  }

  @InputFile
  RegularFileProperty getShadowJarArchive() {
    shadowJarArchive
  }

  @Input
  Property<String> getExecutableBaseName() {
    executableBaseName
  }

  @InputDirectory
  DirectoryProperty getNativeWorkDir() {
    nativeWorkDir
  }

  @TaskAction
  void runCommand() {
    def heap = [
      "-R:MinHeapSize=${minHeap}m",
      "-R:MaxHeapSize=${maxHeap}m",
      "-R:MaxNewSize=${maxNew}m"
    ]
    def jarPath = shadowJarArchive.get().asFile.absolutePath
    def source = ['-jar', jarPath, '-o', executableBaseName.get()]
    def command = EXECUTABLE + parameters*.arg + heap + source
    logger.lifecycle "Executing native-image command -> '${command.join(' ')}'"

    def workDir = nativeWorkDir.get().asFile
    def process = command.execute(null, workDir)
    process.consumeProcessOutput(System.out, System.err)
    process.waitFor()

    if (process.exitValue() != 0) {
      logger.error "Unable to execute native-image: '${process.exitValue}'"
      throw new GradleException("native-image failed")
    }
  }
}

class NativeImagePlugin implements Plugin<Project> {
  @Override
  void apply(Project project) {
    project.tasks.register('nativeImage', NativeImageTask) { t ->
      t.executableBaseName.set(project.name)
      t.nativeWorkDir.set(project.layout.buildDirectory)
      t.shadowJarArchive.set(project.tasks.named('shadowJar').flatMap { it.archiveFile })
    }
  }
}
