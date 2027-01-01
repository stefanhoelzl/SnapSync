package app.snapsync.buildlogic

/** A value as Java source writes it: a `buildConfigField` is pasted into a generated class as it is. */
object JavaLiteral {
    /** [value] as a string literal, escaped. */
    fun of(value: String): String {
        require(value.none { it < ' ' }) { "a deployment value carries a control character" }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }
}
