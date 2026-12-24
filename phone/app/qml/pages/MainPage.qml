import QtQuick 2.6
import Sailfish.Silica 1.0

// Made for a small screen with a keypad: every action has a number key.
Page {
    id: page

    readonly property var update: app.info ? app.info.update : null
    readonly property string phase: update ? update.phase : ""
    property bool checked: false

    readonly property string updateText: {
        switch (phase) {
        case "checking": return qsTr("Checking…")
        case "current": return qsTr("This is the newest version")
        case "available": return qsTr("Version %1 is available").arg(update.version)
        case "downloading": return qsTr("Downloading… %1%").arg(update.percent)
        case "ready": return qsTr("Version %1 is ready to install").arg(update.version)
        case "failed": return update.why
        }
        return ""
    }
    readonly property string updateAction: phase === "available" ? qsTr("Download update")
                                         : phase === "ready" ? qsTr("Install update")
                                         : qsTr("Check for updates")

    function nextUpdateStep() {
        if (!app.info || phase === "checking" || phase === "downloading")
            return
        if (phase === "ready") {
            // Sailfish's installer asks before it changes anything.
            Qt.openUrlExternally("file://" + update.path)
            return
        }
        app.call(phase === "available" ? "download" : "checkUpdate", function () { app.refresh() })
    }

    function openLog(method, title) {
        pageStack.push(Qt.resolvedUrl("LogPage.qml"), { "method": method, "title": title })
    }

    Connections {
        target: app
        onInfoChanged: {
            if (app.info && !page.checked) { // once each time the app starts
                page.checked = true
                if (page.phase === "")
                    page.nextUpdateStep()
            }
        }
    }

    Keys.onPressed: {
        event.accepted = true
        switch (event.key) {
        case Qt.Key_1: nextUpdateStep(); break
        case Qt.Key_2: openLog("phoneLog", qsTr("Phone log")); break
        case Qt.Key_3: openLog("watchLog", qsTr("Watch log")); break
        case Qt.Key_Up: view.scroll(-1); break
        case Qt.Key_Down: view.scroll(1); break
        default: event.accepted = false
        }
    }
    onStatusChanged: if (status === PageStatus.Active) forceActiveFocus()

    SilicaFlickable {
        id: view

        function scroll(direction) {
            contentY = Math.max(0, Math.min(contentHeight - height, contentY + direction * height / 3))
        }

        anchors.fill: parent
        contentHeight: column.height + Theme.paddingLarge

        Column {
            id: column
            width: parent.width
            spacing: Theme.paddingMedium

            PageHeader { title: "WearOut" }

            Label {
                x: Theme.horizontalPageMargin
                width: parent.width - 2 * x
                wrapMode: Text.Wrap
                font.pixelSize: Theme.fontSizeLarge
                color: Theme.highlightColor
                text: app.watchText
            }

            Repeater {
                model: app.info ? app.info.problems : []
                Label {
                    x: Theme.horizontalPageMargin
                    width: column.width - 2 * x
                    wrapMode: Text.Wrap
                    color: Theme.errorColor
                    text: modelData
                }
            }

            DetailItem {
                visible: value.length > 0
                label: qsTr("Last text")
                value: app.info ? app.info.lastText : ""
            }
            DetailItem {
                visible: value.length > 0
                label: qsTr("Phone version")
                value: app.info ? app.info.version : ""
            }
            DetailItem {
                visible: value.length > 0
                label: qsTr("Watch version")
                value: app.info ? app.info.watchVersion : ""
            }

            Label {
                x: Theme.horizontalPageMargin
                width: parent.width - 2 * x
                visible: text.length > 0
                wrapMode: Text.Wrap
                horizontalAlignment: Text.AlignHCenter
                color: Theme.secondaryHighlightColor
                text: page.updateText
            }
            Button {
                anchors.horizontalCenter: parent.horizontalCenter
                enabled: app.info !== null && page.phase !== "checking" && page.phase !== "downloading"
                text: "1  " + page.updateAction
                onClicked: page.nextUpdateStep()
            }
            Button {
                anchors.horizontalCenter: parent.horizontalCenter
                text: "2  " + qsTr("Phone log")
                onClicked: page.openLog("phoneLog", qsTr("Phone log"))
            }
            Button {
                anchors.horizontalCenter: parent.horizontalCenter
                text: "3  " + qsTr("Watch log")
                onClicked: page.openLog("watchLog", qsTr("Watch log"))
            }
        }

        VerticalScrollDecorator {}
    }
}
