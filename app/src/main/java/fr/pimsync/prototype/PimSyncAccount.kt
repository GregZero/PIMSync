package fr.pimsync.prototype

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.content.Context
import android.os.Bundle
import android.provider.ContactsContract

object PimSyncAccount {
    const val ACCOUNT_NAME = "PIMSync"
    const val ACCOUNT_TYPE = "fr.pimsync.prototype.contacts"
    const val AUTHORITY = ContactsContract.AUTHORITY
    const val PREFERENCE_ACCOUNT_ENABLED = "contacts_account_enabled"
    const val PREFERENCE_LAST_CONTACTS_SYNC_RESULT = "contacts_sync_last_result"
    const val PREFERENCE_LAST_CONTACTS_SYNC_TIME = "contacts_sync_last_time"
    // Chiffres du dernier sync pour l'accueil : un simple affichage, l'état réel reste dans le journal.
    const val PREFERENCE_CONTACT_COUNT = "contacts_sync_last_contact_count"
    const val PREFERENCE_CONFLICT_COUNT = "contacts_sync_last_conflict_count"
    const val PREFERENCE_LAST_SYNC_OK = "contacts_sync_last_ok"

    fun account() = Account(ACCOUNT_NAME, ACCOUNT_TYPE)

    /** Ce que les proches partagent, à part : rien de ce compte ne peut partir dans Personnel par erreur. */
    const val COMMON_NAME = "PIMSync Commun"
    /** Type à part : les applis titrent un compte du nom de son type, et les deux comptes s'appelaient « PIMSync ». */
    const val COMMON_TYPE = "fr.pimsync.prototype.commun"
    fun common() = Account(COMMON_NAME, COMMON_TYPE)

    /** Compte Commun jusqu'à la 0.4.68. Voir [CommonFolder.dropLegacyAccount]. */
    fun legacyCommon() = Account(COMMON_NAME, ACCOUNT_TYPE)

    fun isOurs(type: String?) = type == ACCOUNT_TYPE || type == COMMON_TYPE
}

class PimSyncAuthenticator(context: Context) : AbstractAccountAuthenticator(context) {
    private val appContext = context.applicationContext
    override fun editProperties(response: AccountAuthenticatorResponse, accountType: String) = unsupported()

    override fun addAccount(
        response: AccountAuthenticatorResponse,
        accountType: String,
        authTokenType: String?,
        requiredFeatures: Array<out String>?,
        options: Bundle?
    ): Bundle {
        if (accountType == PimSyncAccount.COMMON_TYPE) return Bundle().apply {
            putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
            putString(AccountManager.KEY_ERROR_MESSAGE, "Choisis le dossier Commun dans PIMSync, fenêtre Partage : le compte se crée tout seul.")
        }
        val account = PimSyncAccount.account()
        AccountManager.get(appContext).addAccountExplicitly(account, null, null)
        return Bundle().apply {
            putString(AccountManager.KEY_ACCOUNT_NAME, account.name)
            putString(AccountManager.KEY_ACCOUNT_TYPE, account.type)
            putBoolean(AccountManager.KEY_BOOLEAN_RESULT, true)
        }
    }

    override fun confirmCredentials(response: AccountAuthenticatorResponse, account: Account, options: Bundle?) =
        Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, true) }

    override fun getAuthToken(
        response: AccountAuthenticatorResponse,
        account: Account,
        authTokenType: String,
        options: Bundle?
    ) = unsupported()

    override fun getAuthTokenLabel(authTokenType: String) = "PIMSync"

    override fun updateCredentials(
        response: AccountAuthenticatorResponse,
        account: Account,
        authTokenType: String?,
        options: Bundle?
    ) = unsupported()

    override fun hasFeatures(
        response: AccountAuthenticatorResponse,
        account: Account,
        features: Array<out String>
    ) = Bundle().apply { putBoolean(AccountManager.KEY_BOOLEAN_RESULT, false) }

    private fun unsupported() = Bundle().apply {
        putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
        putString(AccountManager.KEY_ERROR_MESSAGE, "PIMSync ne demande pas d’identifiants distants.")
    }
}
