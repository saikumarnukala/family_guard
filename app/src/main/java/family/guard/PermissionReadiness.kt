package family.guard

data class PermissionReadiness(
    val camera: Boolean = false,
    val microphone: Boolean = false,
    val location: Boolean = false,
    val notifications: Boolean = false,
    val usage: Boolean = false
)
