# Packages files that are already built: see .github/workflows/release.yml.
%global debug_package %{nil}
%global __os_install_post %{nil}
%global _binary_payload w9.gzdio
%global libexec /usr/libexec/harbour-wearout
%global units /usr/lib/systemd/system

Name:       harbour-wearout
Summary:    Connects a Wear OS watch to Sailfish OS
Version:    %{app_version}
Release:    1
License:    Apache-2.0
URL:        https://github.com/IsaakRichards/WearOut
AutoReqProv: no
Requires:   sailfishsilica-qt5
Requires:   nemo-qml-plugin-dbus-qt5
Requires:   libsailfishapp-launcher
Requires:   bluez5

%description
Answer and write texts from a Wear OS watch that runs the WearOut app.

%install
install -Dm755 %{built}/wearoutd %{buildroot}%{libexec}/wearoutd
install -Dm755 %{built}/lekick %{buildroot}%{libexec}/lekick
install -Dm644 %{src}/daemon/wearoutd.service %{buildroot}%{units}/wearoutd.service
install -Dm644 %{src}/wearout-lekick.service %{buildroot}%{units}/wearout-lekick.service
install -Dm644 %{src}/app/harbour-wearout.desktop %{buildroot}/usr/share/applications/harbour-wearout.desktop
mkdir -p %{buildroot}/usr/share/harbour-wearout
cp -r %{src}/app/qml %{buildroot}/usr/share/harbour-wearout/qml
for size in 86 108 128 172; do
    install -Dm644 %{src}/app/icons/$size.png \
        %{buildroot}/usr/share/icons/hicolor/${size}x${size}/apps/harbour-wearout.png
done

%post
# Replace the copies that were installed by hand before this package existed.
for old in wearout-texts lekick; do
    if [ -e /etc/systemd/system/$old.service ]; then
        systemctl disable --now $old.service || :
        rm -f /etc/systemd/system/$old.service /usr/local/bin/$old
    fi
done
systemctl daemon-reload || :
systemctl enable wearout-lekick.service wearoutd.service || :
systemctl restart wearout-lekick.service wearoutd.service || :

%preun
if [ "$1" = 0 ]; then
    systemctl disable --now wearoutd.service wearout-lekick.service || :
fi

%postun
systemctl daemon-reload || :

%files
%defattr(-,root,root,-)
%{libexec}
%{units}/wearoutd.service
%{units}/wearout-lekick.service
/usr/share/harbour-wearout
/usr/share/applications/harbour-wearout.desktop
/usr/share/icons/hicolor/*/apps/harbour-wearout.png
