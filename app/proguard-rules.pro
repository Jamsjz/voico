# Shizuku UserService is instantiated reflectively by Shizuku and must keep
# its exact class name + no-arg constructor.
-keep class com.voico.app.UserKeyService { *; }
-keep class * extends com.voico.app.IUserKeyService$Stub { *; }
