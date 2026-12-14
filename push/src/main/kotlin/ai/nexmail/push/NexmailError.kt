package ai.nexmail.push

/**
 * Something to fix in the app or its setup. Being offline is not one: the SDK
 * tries again by itself.
 */
public sealed class NexmailError {
    /** `initialize` was not given an app key (nxa_...). */
    public data object InvalidAppKey : NexmailError()

    /** A secret API key (nxm_...) is in the app. Revoke it. */
    public data object SecretKeyInApp : NexmailError()

    /** The user ID is empty, too long, not on one line, or has a space at either end. */
    public data object InvalidUserId : NexmailError()

    /**
     * The signature is missing, was not made with this app's signing secret, or
     * does not cover the email.
     */
    public data object InvalidSignature : NexmailError()

    /** google-services.json is not in the app's push settings yet. */
    public data object FirebaseNotSetUp : NexmailError()

    /** Google gave no push token. The phone may lack Google Play services. */
    public data object NoPushToken : NexmailError()

    /**
     * Properties must be text, numbers, booleans, dates, lists and maps of those,
     * up to 8 KB together, and a value a finite number.
     */
    public data object InvalidProperties : NexmailError()

    /**
     * An event was not kept. `code` says why: a name nexmail or your store writes
     * itself, or too many different names.
     */
    public data class EventRefused(public val name: String, public val code: String) : NexmailError()

    /** nexmail refused a request. `code` says why. */
    public data class Refused(public val code: String) : NexmailError()
}
