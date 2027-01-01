@file:Suppress("DiscouragedPrivateApi", "PrivateApi", "DiscouragedApi")

package io.github.hohojia886.pixeltweaks.features.security

import android.os.Bundle
import android.view.View
import androidx.core.net.toUri
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.BroadcastSender
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHealthGuard
import io.github.hohojia886.pixeltweaks.core.xposed.FeatureHook
import io.github.hohojia886.pixeltweaks.core.xposed.HookContext
import io.github.hohojia886.pixeltweaks.core.xposed.HookProceed
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessRuntime
import io.github.hohojia886.pixeltweaks.core.xposed.ProcessTarget
import io.github.hohojia886.pixeltweaks.core.xposed.findField
import io.github.hohojia886.pixeltweaks.core.xposed.findMethod
import io.github.hohojia886.pixeltweaks.core.xposed.hookBeforeGuarded
import io.github.hohojia886.pixeltweaks.core.xposed.hookInterceptGuarded
import io.github.libxposed.api.XposedModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Enables Auto PIN Confirm for any PIN length on Keyguard without requiring the user to press Enter.
 *
 * Intercepts `LockPatternUtils` and automatically learns the user's PIN length upon the first
 * successful unlock attempt in a session, persisting the learned length to DE storage via [IpcContract.PROVIDER_URI].
 */
object EasyUnlockHook : FeatureHook {

    override val name = "EasyUnlock"
    override val targets = setOf(ProcessTarget.SYSTEM_UI)

    private const val TAG = "EasyUnlock"

    private val WATCHED_KEYS = setOf(
        PreferenceKeys.ENABLE_EASY_UNLOCK,
        PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT,
        PreferenceKeys.EXPECTED_PASS_LEN,
    )

    private val isHooked = AtomicBoolean(false)
    @Volatile internal var isEnabled = true
    @Volatile internal var isBypassActive = false
    @Volatile internal var isFirstUnlockDone = false
    @Volatile internal var learnedPinLength = -1

    @Volatile internal var pendingCredentialLength = -1
    @Volatile internal var lastEnteredPinLength = -1
    @Volatile internal var autoConfirmSuspended = false
    @Volatile internal var pendingLengthToSave = -1
    private val hookedCallbackClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val persistenceExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "PXTK_EasyUnlockIo").apply { isDaemon = true }
    }

    /**
     * Installs Keyguard Auto PIN Confirm hooks inside SystemUI and subscribes to live setting updates.
     *
     * @param ctx Active SystemUI [HookContext].
     */
    override fun onHook(ctx: HookContext) {
        if (!isHooked.compareAndSet(false, true)) {
            Logger.d(TAG, "Skipped", "EasyUnlockHook already installed in ${ctx.packageName}")
            return
        }
        applySettingsSnapshot(ctx.settings)
        Logger.i(TAG, "Init", "Initializing EasyUnlockHook (enabled=$isEnabled, bypass=$isBypassActive, len=$learnedPinLength)")

        ctx.settings.observe(WATCHED_KEYS) {
            applySettingsSnapshot(ctx.settings)
            Logger.i(TAG, "Sync", "Settings updated: enabled=$isEnabled, bypass=$isBypassActive, len=$learnedPinLength")
        }

        ctx.runtime.onContextReady {
            val pending = pendingLengthToSave
            applySettingsSnapshot(ctx.settings)
            if (pending in 4..16) {
                learnedPinLength = pending
                saveLearnedLength(pending)
            }
        }

        applyNativeHijack(ctx.module, ctx.classLoader)
    }

    /** Updates volatile fields directly from [settings]. Exposed for unit tests. */
    internal fun applySettingsSnapshot(settings: ModuleSettings) {
        val prevEnabled = isEnabled
        val prevLen = learnedPinLength
        isEnabled = settings.getBoolean(PreferenceKeys.ENABLE_EASY_UNLOCK)
        isBypassActive = settings.getBoolean(PreferenceKeys.ENABLE_EASY_UNLOCK_REBOOT)
        val len = settings.getInt(PreferenceKeys.EXPECTED_PASS_LEN)
        if (len > 0 && pendingLengthToSave !in 4..16) {
            learnedPinLength = len
        }
        if (prevEnabled != isEnabled || (len > 0 && len != prevLen)) {
            autoConfirmSuspended = false
        }
    }

    /** Resets singleton state for unit test isolation. */
    internal fun resetForTest() {
        isHooked.set(false)
        isEnabled = true
        isBypassActive = false
        isFirstUnlockDone = false
        learnedPinLength = -1
        pendingCredentialLength = -1
        lastEnteredPinLength = -1
        autoConfirmSuspended = false
        pendingLengthToSave = -1
        hookedCallbackClasses.clear()
    }

    /** Returns `true` when [args] omits a userId or targets the primary user (`0`). */
    internal fun isUserZeroOrUnspecified(args: List<Any?>): Boolean {
        val userId = args.firstOrNull() as? Int
        return userId == null || userId == 0
    }

    /** Returns `true` when Auto PIN Confirm spoofing is allowed for the given invocation [args]. */
    internal fun shouldSpoofAutoConfirm(args: List<Any?> = emptyList()): Boolean =
        isEnabled && !autoConfirmSuspended && learnedPinLength > 0 &&
            (isBypassActive || isFirstUnlockDone) && isUserZeroOrUnspecified(args)

    /** Returns `true` if 6-digit PIN auto-confirm spoofing is allowed under Direct-Boot/first-unlock policy. */
    internal fun shouldSpoofSixDigitPin(args: List<Any?> = emptyList()): Boolean =
        isEnabled && !autoConfirmSuspended && learnedPinLength == 6 &&
            (isBypassActive || isFirstUnlockDone) && isUserZeroOrUnspecified(args)

    /** Verifies whether a LockPatternUtils credential object represents a numeric PIN rather than pattern/password. */
    internal fun isPinCredential(cred: Any?): Boolean {
        if (cred == null) return false
        val explicitPinFlag = runCatching {
            findMethod(cred.javaClass, "isPin")?.invoke(cred) as? Boolean
        }.onFailure { e ->
            Logger.d(TAG, "Probe", "Credential isPin probe unavailable on ${cred.javaClass.simpleName}: ${e.message}")
        }.getOrNull()
        if (explicitPinFlag != null) {
            return explicitPinFlag
        }
        return when (cred) {
            is CharSequence -> cred.isNotEmpty() && cred.all { it.isDigit() }
            is ByteArray -> cred.isNotEmpty() && cred.all { b -> b in '0'.code.toByte()..'9'.code.toByte() }
            else -> false
        }
    }

    /**
     * Evaluates whether a credential check returned a successful verification result.
     * Explicitly recognizes Boolean `true`, response code `0` (`RESPONSE_OK`), or `isMatched() == true`.
     * Does NOT treat `timeout == 0` as success, preventing false-positive PIN learning on wrong PINs.
     *
     * @param result Raw result object returned by `LockPatternUtils.checkCredential`.
     * @param responseCode Optional integer response code retrieved via `getResponseCode`.
     * @param isMatched Optional boolean match indicator retrieved via `isMatched`.
     * @return True if credential verification succeeded; false otherwise.
     */
    internal fun isCredentialCheckSuccess(result: Any?, responseCode: Int?, isMatched: Boolean?): Boolean {
        if (result is Boolean) return result
        if (responseCode == 0) return true
        if (isMatched == true) return true
        return false
    }

    private fun applyNativeHijack(module: XposedModule, classLoader: ClassLoader) {
        val health = FeatureHealthGuard.handleFor(name)
        runCatching {
            val lpuClass = classLoader.loadClass("com.android.internal.widget.LockPatternUtils")

            lpuClass.declaredMethods.filter {
                it.name == "isAutoPinConfirmEnabled" || it.name == "isAutoPinConfirmSetInSettings"
            }.forEach { m ->
                module.hookInterceptGuarded(m, health) { chain ->
                    if (shouldSpoofAutoConfirm(chain.args)) true else HookProceed
                }
            }

            lpuClass.declaredMethods.filter { it.name == "getPinLength" }.forEach { m ->
                module.hookInterceptGuarded(m, health) { chain ->
                    if (shouldSpoofAutoConfirm(chain.args)) {
                        Logger.i(TAG, "Active", "Spoofed getPinLength -> $learnedPinLength")
                        learnedPinLength
                    } else {
                        HookProceed
                    }
                }
            }

            lpuClass.declaredMethods.filter { it.name == "userHas6DigitPin" }.forEach { m ->
                module.hookInterceptGuarded(m, health) { chain ->
                    if (shouldSpoofSixDigitPin(chain.args)) true else HookProceed
                }
            }

            // Global PIN credential length capture and success verification on LockPatternUtils
            lpuClass.declaredMethods.filter {
                it.name == "checkCredential" || it.name == "verifyCredential" || it.name == "checkPassword"
            }.forEach { m ->
                module.hook(m).intercept { chain ->
                    var callCredLength = -1
                    if (!health.isTripped && isEnabled) {
                        try {
                            val cred = chain.args.find { arg ->
                                arg != null && (arg is CharSequence || arg is ByteArray || arg.javaClass.simpleName.contains("Credential"))
                            }
                            if (isPinCredential(cred)) {
                                val size = getCredentialSize(cred)
                                if (size > 0) {
                                    callCredLength = size
                                    pendingCredentialLength = size
                                    Logger.d(TAG, "Active", "Intercepted PIN credential attempt, size=$size")
                                }
                            } else {
                                pendingCredentialLength = -1
                            }

                            val callbackArg = chain.args.find { arg ->
                                arg != null && (arg.javaClass.simpleName.contains("Callback") || arg.javaClass.interfaces.any { it.simpleName.contains("Callback") })
                            }

                            if (callbackArg != null && hookedCallbackClasses.add(callbackArg.javaClass)) {
                                val targetPrimaryUser = isUserZeroOrUnspecified(chain.args)
                                runCatching {
                                    callbackArg.javaClass.declaredMethods.filter {
                                        it.name == "onChecked" || it.name == "onEarlyMatched" || it.name == "onCredentialVerified"
                                    }.forEach { cbMethod ->
                                        val boolIndex = cbMethod.parameterTypes.indexOfFirst { it == Boolean::class.javaPrimitiveType }
                                        module.hookBeforeGuarded(cbMethod, health) { cbChain ->
                                            if (!isEnabled) return@hookBeforeGuarded
                                            val matched = if (cbMethod.name == "onEarlyMatched") true
                                            else if (boolIndex >= 0) cbChain.args[boolIndex] as? Boolean == true
                                            else false
                                            if (matched && pendingCredentialLength > 0) {
                                                commitLearnedLength(pendingCredentialLength, "LockPatternUtils Callback")
                                            } else if (!matched && targetPrimaryUser) {
                                                autoConfirmSuspended = true
                                                Logger.w(TAG, "Guard", "Suspended Auto PIN Confirm after failed credential callback")
                                            }
                                            pendingCredentialLength = -1
                                            lastEnteredPinLength = -1
                                        }
                                    }
                                }.onFailure { e ->
                                    Logger.e(TAG, "Error", "Failed to hook callback on ${callbackArg.javaClass.name}", e)
                                }
                            }
                            health.recordSuccess()
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${m.name}#pre")
                        }
                    }

                    val result = chain.proceed()

                    if (!health.isTripped && isEnabled && result != null && callCredLength > 0) {
                        try {
                            val resCode = runCatching {
                                findMethod(result.javaClass, "getResponseCode")?.invoke(result) as? Int
                            }.getOrNull()
                            val matched = runCatching {
                                findMethod(result.javaClass, "isMatched")?.invoke(result) as? Boolean
                            }.getOrNull()
                            val isDefinitiveResponse = result is Boolean || resCode != null || matched != null
                            if (isDefinitiveResponse) {
                                if (isCredentialCheckSuccess(result, resCode, matched)) {
                                    commitLearnedLength(callCredLength, "LockPatternUtils Return")
                                } else if (isUserZeroOrUnspecified(chain.args)) {
                                    autoConfirmSuspended = true
                                    Logger.w(TAG, "Guard", "Suspended Auto PIN Confirm after failed credential check")
                                }
                                pendingCredentialLength = -1
                                lastEnteredPinLength = -1
                            }
                            health.recordSuccess()
                        } catch (e: VirtualMachineError) {
                            throw e
                        } catch (t: Throwable) {
                            health.recordFailure(t, "${m.name}#post")
                        }
                    }

                    result
                }
            }

            // Keyguard PIN controller/view candidates (excludes alphanumeric KeyguardPasswordViewController)
            val candidateClassNames = listOf(
                "com.android.keyguard.KeyguardAbsKeyInputViewController",
                "com.android.keyguard.KeyguardPinBasedInputViewController",
                "com.android.keyguard.KeyguardPinViewController",
                "com.android.keyguard.KeyguardAbsKeyInputView",
                "com.android.keyguard.KeyguardPinBasedInputView",
            )

            val candidateFieldNames = listOf(
                "mPasswordEntry",
                "mPinEntry",
                "mEntryView",
                "mPasswordTextView",
                "passwordEntry",
                "mText",
            )

            candidateClassNames.forEach { className ->
                runCatching {
                    val clazz = classLoader.loadClass(className)

                    // Capture entered PIN length BEFORE mPasswordEntry is cleared by verifyPasswordAndUnlock
                    clazz.declaredMethods.filter {
                        it.name == "verifyPasswordAndUnlock" || it.name == "resetPasswordText"
                    }.forEach { m ->
                        module.hookBeforeGuarded(m, health) { chain ->
                            if (!isEnabled) return@hookBeforeGuarded
                            val instance = chain.thisObject ?: return@hookBeforeGuarded
                            captureEnteredPinLength(instance, candidateFieldNames, className)
                        }
                    }

                    // Capture & evaluate entered PIN length cleanly once in a single hook per onPasswordChecked overload
                    clazz.declaredMethods.filter { it.name == "onPasswordChecked" }.forEach { m ->
                        val boolIndex = m.parameterTypes.indexOfFirst { it == Boolean::class.javaPrimitiveType }
                        module.hookBeforeGuarded(m, health) { chain ->
                            if (!isEnabled) {
                                lastEnteredPinLength = -1
                                pendingCredentialLength = -1
                                return@hookBeforeGuarded
                            }
                            val instance = chain.thisObject
                            if (instance != null && lastEnteredPinLength <= 0) {
                                captureEnteredPinLength(instance, candidateFieldNames, className)
                            }
                            val successful = if (boolIndex >= 0) chain.args[boolIndex] as? Boolean == true else false
                            if (successful) {
                                val lengthToSave = if (lastEnteredPinLength > 0) lastEnteredPinLength else pendingCredentialLength
                                if (lengthToSave > 0) {
                                    commitLearnedLength(lengthToSave, className)
                                }
                            } else if (isUserZeroOrUnspecified(chain.args)) {
                                autoConfirmSuspended = true
                                Logger.w(TAG, "Guard", "Suspended Auto PIN Confirm after failed Keyguard PIN check")
                            }
                            lastEnteredPinLength = -1
                            pendingCredentialLength = -1
                        }
                    }
                }.onFailure { e ->
                    if (e is ClassNotFoundException) {
                        Logger.d(TAG, "Probe", "Keyguard candidate class absent: $className")
                    } else {
                        Logger.e(TAG, "Error", "Failed hooking Keyguard candidate $className", e)
                    }
                }
            }
        }.onFailure { e ->
            if (e is ClassNotFoundException) {
                Logger.d(TAG, "Probe", "LockPatternUtils absent in ClassLoader")
            } else {
                Logger.e(TAG, "Error", "Failed to apply native hijacks", e)
            }
        }
    }

    private fun captureEnteredPinLength(instance: Any, candidateFieldNames: List<String>, className: String) {
        if (instance.javaClass.simpleName.contains("PasswordView", ignoreCase = true)) return
        if (instance is View) {
            ProcessRuntime.notifyContextAvailable(instance.context)
        }
        for (fieldName in candidateFieldNames) {
            val entryObj = findField(instance.javaClass, fieldName)?.get(instance) ?: continue
            if (entryObj is View) {
                ProcessRuntime.notifyContextAvailable(entryObj.context)
            }
            val text = findMethod(entryObj.javaClass, "getText")?.invoke(entryObj)
                ?: findMethod(entryObj.javaClass, "getTransformedText")?.invoke(entryObj)
                ?: findField(entryObj.javaClass, "mText")?.get(entryObj)

            val cs = text as? CharSequence ?: continue
            if (cs.isNotEmpty() && cs.all { it.isDigit() }) {
                lastEnteredPinLength = cs.length
                Logger.d(TAG, "Active", "Captured entered PIN length before clear: ${cs.length} (from $className)")
                break
            }
        }
    }

    internal fun commitLearnedLength(length: Int, source: String) {
        if (length !in 4..16) return
        autoConfirmSuspended = false
        isFirstUnlockDone = true
        if (length != learnedPinLength) {
            learnedPinLength = length
            Logger.i(TAG, "Success", "Learned PIN length: $learnedPinLength (from $source)")
            saveLearnedLength(learnedPinLength)
        }
    }

    private fun getCredentialSize(cred: Any?): Int {
        if (cred == null) return 0
        if (cred is CharSequence) return cred.length
        if (cred is ByteArray) return cred.size
        return runCatching {
            val sizeMethod = cred.javaClass.getDeclaredMethod("size").apply { isAccessible = true }
            sizeMethod.invoke(cred) as? Int ?: 0
        }.getOrElse {
            runCatching {
                val sizeField = cred.javaClass.getDeclaredField("mSize").apply { isAccessible = true }
                sizeField.get(cred) as? Int ?: 0
            }.onFailure { e ->
                Logger.d(TAG, "Probe", "Unable to inspect credential size on ${cred.javaClass.simpleName}: ${e.message}")
            }.getOrDefault(0)
        }
    }

    private fun saveLearnedLength(len: Int) {
        val ctx = ProcessRuntime.currentContext
        if (ctx == null) {
            pendingLengthToSave = len
            Logger.w(TAG, "Save", "Deferred saving learned PIN length=$len: ProcessRuntime context not bound yet")
            return
        }
        pendingLengthToSave = -1
        persistenceExecutor.execute {
            runCatching {
                val bundle = Bundle().apply { putInt(PreferenceKeys.EXPECTED_PASS_LEN, len) }
                ctx.contentResolver.call(IpcContract.PROVIDER_URI.toUri(), "put", null, bundle)
                BroadcastSender.sendUpdateBroadcast(ctx, PreferenceKeys.EXPECTED_PASS_LEN, len)
            }.onFailure { e ->
                Logger.e(TAG, "Save", "Failed to persist learned PIN length", e)
            }
        }
    }
}
