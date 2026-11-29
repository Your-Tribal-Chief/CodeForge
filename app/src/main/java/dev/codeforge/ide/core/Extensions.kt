package dev.codeforge.ide.core

/** A popular extension installable into code-server from Open VSX. */
data class VsxExtension(val id: String, val name: String, val note: String)

object Extensions {
    /** All verified to be published on Open VSX. Microsoft-only extensions (Pylance, Copilot, C/C++ IntelliSense) are not. */
    val popular = listOf(
        VsxExtension("llvm-vs-code-extensions.vscode-clangd", "clangd", "C/C++ IntelliSense via clangd (install clangd too)"),
        VsxExtension("redhat.java", "Language Support for Java", "Bundles its own jdtls; needs OpenJDK 21"),
        VsxExtension("rust-lang.rust-analyzer", "rust-analyzer", "Rust IntelliSense"),
        VsxExtension("ms-python.python", "Python", "Python support (Open VSX build; no Pylance)"),
        VsxExtension("detachhead.basedpyright", "basedpyright", "Pylance-style Python type checking and completion"),
        VsxExtension("esbenp.prettier-vscode", "Prettier", "Code formatter"),
        VsxExtension("dbaeumer.vscode-eslint", "ESLint", "JavaScript/TypeScript linting"),
        VsxExtension("eamodio.gitlens", "GitLens", "Git blame, history, comparisons"),
        VsxExtension("mhutchie.git-graph", "Git Graph", "Visual commit graph"),
        VsxExtension("saoudrizwan.claude-dev", "Cline", "Agentic coding assistant (bring your own API key)"),
        VsxExtension("rooveterinaryinc.roo-cline", "Roo Code", "Agentic coding assistant (bring your own API key)"),
    )
}
