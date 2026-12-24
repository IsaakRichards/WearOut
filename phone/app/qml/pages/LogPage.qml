import QtQuick 2.6
import Sailfish.Silica 1.0

Page {
    id: page

    property string method
    property string title
    property string text
    property bool loading: true

    function load() {
        loading = true
        app.call(method, function (answer) {
            loading = false
            text = answer === null ? qsTr("The WearOut service is not running")
                                   : answer || qsTr("Nothing logged yet")
        })
    }

    function copy() {
        Clipboard.text = text
        note.text = qsTr("Copied")
    }

    Component.onCompleted: load()
    onStatusChanged: if (status === PageStatus.Active) forceActiveFocus()

    Keys.onPressed: {
        event.accepted = true
        switch (event.key) {
        case Qt.Key_1: copy(); break
        case Qt.Key_2: load(); break
        case Qt.Key_Up: view.scroll(-1); break
        case Qt.Key_Down: view.scroll(1); break
        default: event.accepted = false
        }
    }

    BusyIndicator {
        anchors.centerIn: parent
        size: BusyIndicatorSize.Large
        running: page.loading
    }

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

            PageHeader { title: page.title }

            Row {
                anchors.horizontalCenter: parent.horizontalCenter
                spacing: Theme.paddingMedium
                Button {
                    preferredWidth: Theme.buttonWidthExtraSmall
                    text: "1  " + qsTr("Copy")
                    onClicked: page.copy()
                }
                Button {
                    preferredWidth: Theme.buttonWidthExtraSmall
                    text: "2  " + qsTr("Reload")
                    onClicked: page.load()
                }
            }
            Label {
                id: note
                anchors.horizontalCenter: parent.horizontalCenter
                visible: text.length > 0
                color: Theme.secondaryHighlightColor
            }
            Label {
                x: Theme.horizontalPageMargin
                width: parent.width - 2 * x
                visible: !page.loading
                wrapMode: Text.WrapAtWordBoundaryOrAnywhere
                font.pixelSize: Theme.fontSizeExtraSmall
                text: page.text
            }
        }

        VerticalScrollDecorator {}
    }
}
