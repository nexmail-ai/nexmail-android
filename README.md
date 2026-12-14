# nexmail push for Android

App push through nexmail. Android 7 (API 24) and later, with Google Play services.

You do not need `google-services.json` in your app, or the Google Services Gradle
plugin: the SDK gets that setup from nexmail.

Not released yet: the package is not published, and push is not open to every
nexmail account.

## Set up

1. In nexmail, open the brand's Sending settings, add your app under App push,
   and upload your two Firebase files. Copy the app key (`nxa_...`).
2. Add the library to your app: `implementation("ai.nexmail:push:0.1.0")`.
3. Start it in your Application class:

```kotlin
class MyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Nexmail.initialize(this, "nxa_...")
        Nexmail.onOpened { notification ->
            // Go to notification.url, or use notification.data.
        }
    }
}
```

Then ask for permission where it makes sense in your app:

```kotlin
Nexmail.requestPermission(activity) { allowed -> }
```

## People

```kotlin
Nexmail.login(user.id, signature)  // after sign-in, and at each start
Nexmail.logout()                   // at sign-out
```

`signature` proves that this person really is that user. The app key is public, so
without one, anyone could log in with someone else's user ID and get their pushes.
Your server makes it when the person signs in and returns it with your own sign-in
response: the hex HMAC-SHA256 of the user ID, with the app's signing secret. Never
make it in the app.

On your server:

```js
// Node.js
const signature = crypto
  .createHmac('sha256', process.env.NEXMAIL_PUSH_SIGNING_SECRET)
  .update(userId) // or `${userId}\n${email}` when the app passes the email
  .digest('hex');
```

```python
# Python
signature = hmac.new(secret.encode(), user_id.encode(), hashlib.sha256).hexdigest()
```

Both work offline: the latest one is sent when the phone is back.

If nexmail should know their email, pass it too. The signature must then be of the
user ID, a newline and the email:

```kotlin
Nexmail.login(user.id, signature, email = user.email)
```

## What they do

```kotlin
Nexmail.identify(firstName = "Ana", lastName = "Silva", properties = mapOf("plan" to "pro"))
Nexmail.track("Workout Finished", properties = mapOf("minutes" to 32))
```

`login` says who the person is; `identify` adds what you know about them, so it takes
no user ID. Properties merge into what is
there, `null` removes one, and only a change is sent, so you can call it at each
start. `track` records an event, which can start a flow.

Both are kept on the phone until they are sent, for up to 7 days and 500 events.
What is done before anyone signs in goes to whoever signs in next. Anything an app
says can be faked by someone determined, so send orders from your server; nexmail
refuses them from an app.

## Set up with a coding agent

Paste this into your agent, with your app key:

```text
Add nexmail push to this app. Read the README of nexmail-android (github.com/nexmail-ai/nexmail-android) first and follow it.
My app key is nxa_...

- Add the Gradle dependency and start it in the Application class.
- Add no google-services.json and no Firebase plugin. If the app has its own
  FirebaseMessagingService, pass messages to Nexmail.handleMessage.
- On the server, return a push signature with the sign-in response: the hex
  HMAC-SHA256 of the user ID, with the secret in NEXMAIL_PUSH_SIGNING_SECRET.
  Never put that secret, or an API key (nxm_...), in the app.
- Call login after sign-in and at each start while signed in, and logout at
  sign-out.
- In onOpened, send the push's url through this app's own navigation.
- Ask for permission at a moment that makes sense, not at first launch.
- Print onError, and tell me what I still have to do by hand.
```

## Icon

Android shows the icon as a white shape, so give it one made for that:

```xml
<meta-data
    android:name="com.google.firebase.messaging.default_notification_icon"
    android:resource="@drawable/ic_notification" />
```

`default_notification_color` works the same way. To rename the notification
channel in the phone's settings, override the string `nexmail_push_channel_name`.

## If your app already uses Firebase Cloud Messaging

Only one service in an app gets messages, and yours is picked. Pass ours on:

```kotlin
override fun onMessageReceived(message: RemoteMessage) {
    if (Nexmail.handleMessage(this, message)) return
    // yours
}
```

## When something is wrong

```kotlin
Nexmail.onError { error -> Log.w("push", "$error") }
```

It reports what you can fix: a wrong app key, a bad signature, missing Firebase
files. The SDK logs the same, and never logs a token, a user ID or a push's
content.

## Privacy

The SDK sends nexmail your user ID, an ID made for this install, the push token,
the permission, the app and Android version, the phone's model, its language and
time zone, which pushes were tapped, and whatever you pass to `login`, `identify`
and `track`. There is no tracking across apps.

It uses Google's Firebase Cloud Messaging library, which registers the install
with Google to get the push token. The SDK does not turn on that library's
Analytics or BigQuery reporting, and `./gradlew check` fails if it ever did.
