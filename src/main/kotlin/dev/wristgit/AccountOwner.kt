package dev.wristgit

/** Keep the original encryption namespace across renames. Version 0.7.0 stored only login. */
internal data class AccountOwner(val storageName: String, val id: Long) {
    fun matches(verifiedLogin: String, verifiedId: Long): Boolean =
        verifiedId > 0 && verifiedLogin.isNotBlank() &&
            if (id > 0) verifiedId == id else storageName.equals(verifiedLogin, ignoreCase = true)
}
