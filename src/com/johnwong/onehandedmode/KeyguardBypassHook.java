package com.johnwong.onehandedmode;

import android.os.Handler;
import android.os.Looper;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import io.github.libxposed.api.XposedModule;

/**
 * Memory-only temporary keyguard security bypass active strictly while Top Window Mode is running
 * AND the user has explicitly opted in after acknowledging the security prompt.
 *
 * Scoped purely inside com.android.systemui memory — never modifies LockSettings storage,
 * Keystore, or persistent device credentials. Turning off Top Window Mode, triple-pressing
 * Volume-Down, or rebooting immediately restores full authentication.
 */
final class KeyguardBypassHook {
    private static volatile boolean installed;
    private static volatile boolean active;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<Object> STATE_CONTROLLERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Object> KEYGUARD_MANAGERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static volatile Method stateUpdateMethod;
    private static volatile Method notifyAuthMethod;

    private KeyguardBypassHook() {}

    static boolean isInstalled() {
        return installed;
    }

    static boolean isActive() {
        return active;
    }

    static void setActive(boolean enable) {
        if (active == enable) return;
        active = enable;
        Diagnostics.add("锁屏密码验证屏蔽状态变更为: " + enable);
        refreshKeyguardControllers();
    }

    private static void refreshKeyguardControllers() {
        Method update = stateUpdateMethod;
        MAIN.post(() -> {
            synchronized (STATE_CONTROLLERS) {
                for (Object ctrl : STATE_CONTROLLERS) {
                    if (ctrl == null) continue;
                    try {
                        if (update != null) {
                            update.invoke(ctrl, false);
                        }
                        if (active) {
                            forceUnlockedFields(ctrl);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        });
    }

    private static void forceUnlockedFields(Object stateCtrl) {
        try { Reflect.setField(stateCtrl, "mSecure", false); } catch (Throwable ignored) {}
        try { Reflect.setField(stateCtrl, "mCanDismissLockScreen", true); } catch (Throwable ignored) {}
        try { Reflect.setField(stateCtrl, "mTrusted", true); } catch (Throwable ignored) {}
        try { Reflect.setField(stateCtrl, "mFaceEnrolledAndEnabled", false); } catch (Throwable ignored) {}
    }

    private static void dismissViaKeyguardManagers() {
        Method auth = notifyAuthMethod;
        if (auth == null) return;
        MAIN.post(() -> {
            synchronized (KEYGUARD_MANAGERS) {
                for (Object mgr : KEYGUARD_MANAGERS) {
                    if (mgr == null) continue;
                    try {
                        auth.invoke(mgr, false);
                    } catch (Throwable ignored) {}
                }
            }
        });
    }

    static void install(XposedModule module, ClassLoader loader) {
        int hookCount = 0;

        // 1. In-process LockPatternUtils inside SystemUI (does NOT touch system_server or disk credentials)
        try {
            Class<?> lpuClass = Reflect.findClassOrNull("com.android.internal.widget.LockPatternUtils", loader);
            if (lpuClass != null) {
                for (String mName : new String[] {
                        "isSecure", "isLockPasswordEnabled", "isLockPatternEnabled", "isBiometricAllowedForUser"
                }) {
                    for (Method m : Reflect.named(lpuClass, mName)) {
                        if (m.getReturnType() == boolean.class) {
                            module.deoptimize(m);
                            module.hook(m).intercept(chain -> active ? Boolean.FALSE : chain.proceed());
                            hookCount++;
                        }
                    }
                }
                for (Method m : Reflect.named(lpuClass, "getKeyguardStoredPasswordQuality")) {
                    if (m.getReturnType() == int.class) {
                        module.deoptimize(m);
                        module.hook(m).intercept(chain -> active ? 0 : chain.proceed());
                        hookCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("LockPatternUtils Hook 跳过: " + Diagnostics.concise(t));
        }

        // 2. KeyguardSecurityModel.getSecurityMode(int) -> SecurityMode.None
        try {
            Class<?> modelClass = Reflect.findClassOrNull("com.android.keyguard.KeyguardSecurityModel", loader);
            Class<?> modeEnum = Reflect.findClassOrNull("com.android.keyguard.KeyguardSecurityModel$SecurityMode", loader);
            if (modelClass != null && modeEnum != null) {
                Object noneMode = Enum.valueOf(modeEnum.asSubclass(Enum.class), "None");
                Method getMode = Reflect.findMethodOrNull(modelClass, "getSecurityMode", int.class);
                if (getMode != null) {
                    module.deoptimize(getMode);
                    module.hook(getMode).intercept(chain -> active ? noneMode : chain.proceed());
                    hookCount++;
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("KeyguardSecurityModel Hook 跳过: " + Diagnostics.concise(t));
        }

        // 3. KeyguardUpdateMonitor: skip bouncer + trust + suppress face/fingerprint prompts
        try {
            Class<?> monitorClass = Reflect.findClassOrNull("com.android.keyguard.KeyguardUpdateMonitor", loader);
            if (monitorClass != null) {
                for (String trueMethod : new String[] {
                        "getUserCanSkipBouncer", "getUserHasTrust", "forceIsDismissibleIsKeepingDeviceUnlocked"
                }) {
                    for (Method m : Reflect.named(monitorClass, trueMethod)) {
                        if (m.getReturnType() == boolean.class) {
                            module.deoptimize(m);
                            module.hook(m).intercept(chain -> active ? Boolean.TRUE : chain.proceed());
                            hookCount++;
                        }
                    }
                }
                for (String falseMethod : new String[] {
                        "isUnlockWithFacePossible", "isUnlockingWithBiometricAllowed",
                        "isUnlockWithFingerprintPossible", "shouldListenForFingerprint"
                }) {
                    for (Method m : Reflect.named(monitorClass, falseMethod)) {
                        if (m.getReturnType() == boolean.class) {
                            module.hook(m).intercept(chain -> active ? Boolean.FALSE : chain.proceed());
                            hookCount++;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("KeyguardUpdateMonitor Hook 跳过: " + Diagnostics.concise(t));
        }

        // 4. HyperOS / MIUI face unlock & fingerprint injectors
        try {
            Class<?> miuiFace = Reflect.findClassOrNull(
                    "com.miui.keyguard.biometrics.faceunlock.MiuiFaceUnlockManager", loader);
            if (miuiFace != null) {
                for (Method m : Reflect.named(miuiFace, "isFaceAuthEnabled")) {
                    if (m.getReturnType() == boolean.class) {
                        module.deoptimize(m);
                        module.hook(m).intercept(chain -> active ? Boolean.FALSE : chain.proceed());
                        hookCount++;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            Class<?> miuiMonInj = Reflect.findClassOrNull(
                    "com.android.keyguard.injector.KeyguardUpdateMonitorInjector", loader);
            if (miuiMonInj != null) {
                for (Method m : Reflect.named(miuiMonInj, "shouldListenForFingerprint")) {
                    if (m.getReturnType() == boolean.class) {
                        module.hook(m).intercept(chain -> active ? Boolean.FALSE : chain.proceed());
                        hookCount++;
                    }
                }
            }
        } catch (Throwable ignored) {}

        // 5. KeyguardStateControllerImpl: track instances from both ctor and live calls, override update() fields
        try {
            Class<?> stateCtrlClass = Reflect.findClassOrNull(
                    "com.android.systemui.statusbar.policy.KeyguardStateControllerImpl", loader);
            if (stateCtrlClass != null) {
                stateUpdateMethod = Reflect.findMethodOrNull(stateCtrlClass, "update", boolean.class);
                for (Constructor<?> ctor : stateCtrlClass.getDeclaredConstructors()) {
                    module.hook(ctor).intercept(chain -> {
                        Object res = chain.proceed();
                        STATE_CONTROLLERS.add(chain.getThisObject());
                        return res;
                    });
                }
                if (stateUpdateMethod != null) {
                    module.deoptimize(stateUpdateMethod);
                    module.hook(stateUpdateMethod).intercept(chain -> {
                        Object self = chain.getThisObject();
                        STATE_CONTROLLERS.add(self);
                        Object res = chain.proceed();
                        if (active) forceUnlockedFields(self);
                        return res;
                    });
                    hookCount++;
                }
                for (Method m : Reflect.named(stateCtrlClass, "isMethodSecure")) {
                    if (m.getReturnType() == boolean.class) {
                        module.deoptimize(m);
                        module.hook(m).intercept(chain -> {
                            STATE_CONTROLLERS.add(chain.getThisObject());
                            return active ? Boolean.FALSE : chain.proceed();
                        });
                        hookCount++;
                    }
                }
                for (Method m : Reflect.named(stateCtrlClass, "notifyKeyguardState")) {
                    module.hook(m).intercept(chain -> {
                        Object self = chain.getThisObject();
                        STATE_CONTROLLERS.add(self);
                        Object res = chain.proceed();
                        if (active) forceUnlockedFields(self);
                        return res;
                    });
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("KeyguardStateControllerImpl Hook 跳过: " + Diagnostics.concise(t));
        }

        // 6. KeyguardViewMediator.isSecure() -> false
        try {
            Class<?> mediatorClass = Reflect.findClassOrNull(
                    "com.android.systemui.keyguard.KeyguardViewMediator", loader);
            if (mediatorClass != null) {
                for (Method m : Reflect.named(mediatorClass, "isSecure")) {
                    if (m.getReturnType() == boolean.class) {
                        module.deoptimize(m);
                        module.hook(m).intercept(chain -> active ? Boolean.FALSE : chain.proceed());
                        hookCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("KeyguardViewMediator Hook 跳过: " + Diagnostics.concise(t));
        }

        // 7. KeyguardBypassController: disable face-bypass-straight-to-home so swipe-up behaves like None lock
        try {
            Class<?> bypassClass = Reflect.findClassOrNull(
                    "com.android.systemui.statusbar.phone.KeyguardBypassController", loader);
            if (bypassClass != null) {
                Method canBypass = Reflect.findMethodOrNull(bypassClass, "canBypass");
                if (canBypass != null) {
                    module.hook(canBypass).intercept(chain -> active ? Boolean.FALSE : chain.proceed());
                    hookCount++;
                }
            }
        } catch (Throwable ignored) {}

        // 8. Final safety net: intercept bouncer presentation so PIN/pattern/password pad never pops up
        try {
            Class<?> vmClass = Reflect.findClassOrNull(
                    "com.android.systemui.statusbar.phone.StatusBarKeyguardViewManager", loader);
            if (vmClass != null) {
                notifyAuthMethod = Reflect.findMethodOrNull(vmClass, "notifyKeyguardAuthenticated", boolean.class);
                for (Constructor<?> ctor : vmClass.getDeclaredConstructors()) {
                    module.hook(ctor).intercept(chain -> {
                        Object res = chain.proceed();
                        KEYGUARD_MANAGERS.add(chain.getThisObject());
                        return res;
                    });
                }
                for (String showName : new String[] {"showPrimaryBouncer", "showBouncer"}) {
                    for (Method m : Reflect.named(vmClass, showName)) {
                        module.deoptimize(m);
                        module.hook(m).intercept(chain -> {
                            Object self = chain.getThisObject();
                            KEYGUARD_MANAGERS.add(self);
                            if (active) {
                                Method auth = notifyAuthMethod;
                                if (auth != null) {
                                    try { auth.invoke(self, false); } catch (Throwable ignored) {}
                                }
                                return m.getReturnType() == boolean.class ? Boolean.FALSE : null;
                            }
                            return chain.proceed();
                        });
                        hookCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Diagnostics.add("StatusBarKeyguardViewManager Hook 跳过: " + Diagnostics.concise(t));
        }

        try {
            Class<?> interactorClass = Reflect.findClassOrNull(
                    "com.android.systemui.bouncer.domain.interactor.PrimaryBouncerInteractor", loader);
            if (interactorClass != null) {
                for (Method m : Reflect.named(interactorClass, "show")) {
                    if (m.getReturnType() == boolean.class) {
                        module.deoptimize(m);
                        module.hook(m).intercept(chain -> {
                            if (active) {
                                dismissViaKeyguardManagers();
                                return Boolean.FALSE;
                            }
                            return chain.proceed();
                        });
                        hookCount++;
                    }
                }
            }
        } catch (Throwable ignored) {}

        installed = hookCount > 0;
        Diagnostics.add("锁屏密码验证屏蔽引擎已就绪: hooks=" + hookCount);
    }
}
