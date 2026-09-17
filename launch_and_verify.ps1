# Deploy models to Samsung Galaxy S25 Ultra
$SERIAL = "R5CY70DNFKY"


# Launch BindX first (needs to be running to serve inference)
adb -s $SERIAL shell am start -n org.bindx.runtime/.ui.MainActivity

# Then launch Spoke Chat
adb -s $SERIAL shell am start -n org.bindx.chat/.MainActivity