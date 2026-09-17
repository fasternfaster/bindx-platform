# Deploy models to Samsung Galaxy S25 Ultra
$SERIAL = "R5CY70DNFKY"


# Launch AI Hub first (needs to be running to serve inference)
adb -s $SERIAL shell am start -n com.aihub.daemon/.ui.MainActivity

# Then launch Spoke Chat
adb -s $SERIAL shell am start -n io.aihub.sample.chat/.MainActivity