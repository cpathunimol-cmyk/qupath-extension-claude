plugins {
    id("com.gradleup.shadow") version "8.3.5"
    id("qupath-conventions")
}

qupathExtension {
    name = "qupath-extension-claude"
    group = "io.github.qupath"
    version = "0.2.1"
    description = "QuPath LLM Assistant: Claude Code, Ollama, colibri and AnythingLLM in QuPath"
    automaticModule = "io.github.qupath.extension.claude"
}

dependencies {
    shadow(libs.bundles.qupath)
    shadow(libs.bundles.logging)
    shadow(libs.qupath.fxtras)
}
