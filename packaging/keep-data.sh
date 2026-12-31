#!/usr/bin/env bash
# Changes the template of the Windows installer, so that it never deletes the data of the user and can install to
# AppData/Local/Programs.
# Usage: packaging/keep-data.sh <template of the JDK> <changed file>
#
# When jpackage's installer removes a version, also during an update, it deletes the installation folder with everything
# in it. The path of this folder is in the registry, from where it gets into a property. Without the property, this
# step does nothing, and Windows removes only the files that it has installed.
#
# - ClearFolder clears the property, because the user can choose a folder that has other files.
# - ForgetOldFolder deletes the path of version 1.2.1 before this version is removed. Its installation folder is the
#   data folder of newer versions, so installing it again and then updating would delete the list of servers.
# - INSTALLDIR is the folder that the user has chosen for the previous version. An update from inside the application
#   does not ask for it again, and would otherwise use the default folder. Version 1.2.1 and earlier did not save it.
# - ProgramsFolder removes the folder Programs if it is empty. Windows Installer needs such an entry for each folder in
#   the home folder, but jpackage only adds them for the installation folder and those in it.
set -euo pipefail

# jpackage calculates these names, and they are always the same. The references to them stop the build if a new JDK uses
# others.
property=RM_RF48431AECBD69377EA800D62616352F20
programs=dir3b50371ef2d03bb0b1971278ecbab3a3

# Adds the lines after the line with the anchor.
add() {
    if [ "$(grep -cF "$1" "$file")" -ne 1 ]; then
        echo "The template of this JDK is different: $1. Check what has changed in $file." >&2
        exit 1
    fi
    sed "\|$1|r /dev/stdin" "$file" > "$file.new"
    mv "$file.new" "$file"
}

file="$2"
cp "$1" "$file"
# Windows replaces a property that does not exist, such as SpawnhelmNoFolder, with nothing.
add '<UIRef Id="JpUI"/>' << EOF
    <PropertyRef Id="$property"/>
    <Property Id="INSTALLDIR">
      <RegistrySearch Id="PreviousFolder" Root="HKCU" Key="Software\justedlev\Spawnhelm" Name="Folder" Type="raw"/>
    </Property>
    <CustomAction Id="ClearFolder" Property="$property" Value="[SpawnhelmNoFolder]"/>
    <CustomAction Id="SetForgetOldFolder" Property="WixQuietExecCmdLine"
      Value="&quot;[SystemFolder]reg.exe&quot; delete HKCU\Software\justedlev\Spawnhelm\1.2.1 /v $property /f"/>
    <CustomAction Id="ForgetOldFolder" BinaryKey="WixCA" DllEntry="WixQuietExec" Execute="immediate"
      Return="ignore"/>
    <DirectoryRef Id="$programs">
      <Component Id="ProgramsFolder" Guid="*">
        <RegistryValue Root="HKCU" Key="Software\justedlev\Spawnhelm" Name="ProgramsFolder" Type="string" Value="1"
          KeyPath="yes"/>
        <RegistryValue Root="HKCU" Key="Software\justedlev\Spawnhelm" Name="Folder" Type="string" Value="[INSTALLDIR]"/>
        <RemoveFolder Id="ProgramsFolder" On="uninstall"/>
      </Component>
    </DirectoryRef>
EOF
add '<ComponentGroupRef Id="FragmentOsCondition"/>' << EOF
      <ComponentRef Id="ProgramsFolder"/>
EOF
add '<LaunchConditions Before="AppSearch"/>' << EOF
      <Custom Action="ClearFolder" After="AppSearch"/>
      <Custom Action="ForgetOldFolder" Before="RemoveExistingProducts">Not Installed</Custom>
      <Custom Action="SetForgetOldFolder" Before="ForgetOldFolder">Not Installed</Custom>
EOF
