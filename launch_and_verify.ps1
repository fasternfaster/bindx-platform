# Launch BindX and Spoke Chat on a connected device
param([string]$Serial = $env:ANDROID_SERIAL)

$adbArgs = if ($Serial) { @('-s', $Serial) } else { @() }

# Launch BindX first (needs to be running to serve inference)
& adb @adbArgs shell am start -n org.bindx.runtime/.ui.MainActivity

# Then launch Spoke Chat
& adb @adbArgs shell am start -n org.bindx.chat/.MainActivity
