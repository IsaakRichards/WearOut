module github.com/IsaakRichards/WearOut/phone/daemon

go 1.23

replace golang.org/x/sys => github.com/golang/sys v0.27.0

require (
	github.com/godbus/dbus/v5 v5.2.4
	github.com/mattn/go-sqlite3 v1.14.55
)

require golang.org/x/sys v0.27.0 // indirect
