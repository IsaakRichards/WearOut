import QtQuick 2.6
import Sailfish.Silica 1.0
import Nemo.DBus 2.0
import "pages"

ApplicationWindow {
    id: app

    // The daemon's last answer. Null while it cannot be reached.
    property var info: null

    readonly property string watchText: !info ? qsTr("The WearOut service is not running")
                                        : info.watch ? qsTr("Watch connected") : qsTr("Watch not connected")

    function refresh() {
        daemon.typedCall("status", [], function (json) {
            app.info = JSON.parse(json)
        }, function () {
            app.info = null
        })
    }

    function call(method, done) {
        daemon.typedCall(method, [], done, function () { done(null) })
    }

    allowedOrientations: defaultAllowedOrientations
    initialPage: Component { MainPage {} }
    cover: Qt.resolvedUrl("cover/CoverPage.qml")

    DBusInterface {
        id: daemon
        service: "io.github.isaakrichards.WearOut"
        path: "/io/github/isaakrichards/WearOut"
        iface: "io.github.isaakrichards.WearOut"
    }

    Timer {
        interval: 2000
        running: Qt.application.active
        repeat: true
        triggeredOnStart: true
        onTriggered: app.refresh()
    }
}
