#!/usr/bin/env bash
# Changes the template of the Windows installer, so that a failed update brings the previous version back.
# Usage: packaging/change-installer.sh <main.wxs of the JDK> <changed file>
set -euo pipefail

old='<RemoveExistingProducts Before="CostInitialize"/>'
if [ "$(grep -cF "$old" "$1")" -ne 1 ] || [ "$(grep -c '<Media Id=' "$1")" -ne 1 ]; then
    echo "The template of this JDK is different. Check what has changed in $1." >&2
    exit 1
fi
# Windows decides which files to install while the previous version is still there. The property makes it install all
# of them, also those that it would skip because the previous version has the same or a newer one.
sed -e "s|$old|<RemoveExistingProducts After=\"InstallInitialize\"/>|" \
    -e 's|^\( *\)<Media Id=|\1<Property Id="REINSTALLMODE" Value="amus"/>\n&|' "$1" > "$2"
