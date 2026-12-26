#!/usr/bin/env bash
# Changes the template of the Windows installer:
# - A failed update brings the previous version back.
# - An update keeps the settings of the user, which are in the installation folder.
# - An update installs into the folder of the previous version, where these settings are.
# Usage: packaging/change-installer.sh <main.wxs of the JDK> <changed file>
set -euo pipefail

# jpackage saves the installation folder in this property. If it is set, the installer deletes everything in that folder
# when a version is removed. The number is the MD5 checksum of "rm_rf@installdir", written as a UUID. If a new JDK uses
# another name, the reference to the property below stops the build.
cleaner=RM_RF48431AECBD69377EA800D62616352F20

remove='<RemoveExistingProducts Before="CostInitialize"/>'
for anchor in "$remove" '<Media Id=' '</Upgrade>' '<ComponentGroupRef Id="Files"/>' '<InstallExecuteSequence>' \
    '<InstallUISequence>'; do
    if [ "$(grep -cF "$anchor" "$1")" -ne 1 ]; then
        echo "The template of this JDK is different: $anchor. Check what has changed in $1." >&2
        exit 1
    fi
done

parts="$(mktemp -d)"
trap 'rm -r "$parts"' EXIT
# The registry value exists while a version is installed. While an update removes the previous version, Windows sets
# UPGRADINGPRODUCTCODE for the installer of that version. It then deletes only its own files.
cat > "$parts/product" <<END
    <Property Id="PREVIOUSDIR">
      <RegistrySearch Id="PreviousDir" Root="HKCU" Key="Software\\\$(var.JpAppVendor)\\\$(var.JpAppName)"
        Name="InstallDir" Type="raw"/>
    </Property>
    <CustomAction Id="UsePreviousDir" Property="INSTALLDIR" Value="[PREVIOUSDIR]"/>
    <DirectoryRef Id="INSTALLDIR">
      <Component Id="InstallDirValue" Guid="{3DF23903-93D5-4CE5-B104-8D9D80193C3A}" Win64="yes">
        <RegistryValue Root="HKCU" Key="Software\\\$(var.JpAppVendor)\\\$(var.JpAppName)"
          Name="InstallDir" Type="string" Value="[INSTALLDIR]" KeyPath="yes"/>
      </Component>
    </DirectoryRef>
    <PropertyRef Id="$cleaner"/>
    <CustomAction Id="KeepSettings" Property="$cleaner" Value=""/>
END
cat > "$parts/ui" <<'END'
      <Custom Action="UsePreviousDir" After="AppSearch">PREVIOUSDIR AND NOT INSTALLDIR</Custom>
END
cat "$parts/ui" - > "$parts/execute" <<'END'
      <Custom Action="KeepSettings" After="AppSearch">UPGRADINGPRODUCTCODE</Custom>
END

# Windows decides which files to install while the previous version is still there. REINSTALLMODE makes it install all
# of them, also those that it would skip because the previous version has the same or a newer one.
sed -e "s|$remove|<RemoveExistingProducts After=\"InstallInitialize\"/>|" \
    -e 's|^\( *\)<Media Id=|\1<Property Id="REINSTALLMODE" Value="amus"/>\n&|' \
    -e 's|^\( *\)<ComponentGroupRef Id="Files"/>|&\n\1<ComponentRef Id="InstallDirValue"/>|' \
    -e "/<\/Upgrade>/r $parts/product" \
    -e "/<InstallExecuteSequence>/r $parts/execute" \
    -e "/<InstallUISequence>/r $parts/ui" "$1" > "$2"
