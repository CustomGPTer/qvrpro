#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
# Forks must keep the torusapps.com credit. See NOTICE.
import pathlib,os,subprocess
root=pathlib.Path(__file__).resolve().parents[1];out=root/'build-tests';out.mkdir(exist_ok=True)
source=root/'app/src/main/java/uk/jj/qvrpro';tests=root/'app/src/test/java/uk/jj/qvrpro'
files=[root/'build-sdk/generated/uk/jj/qvrpro/R.java',tests/'Str.java',source/'AccessPolicy.java',tests/'AccessPolicyTest.java',source/'RecordingListPolicy.java',source/'SettingsHelp.java',tests/'RecordingListPolicyTest.java',source/'CapturePolicy.java',source/'SettingsScrollState.java',source/'WidgetSizing.java',source/'EncryptedClip.java',tests/'EncryptedClipTest.java',tests/'CapturePolicyTest.java',tests/'InterfacePolicyTest.java']
ecj=os.environ.get('ECJ_JAR')
cmd=['java','-jar',ecj,'-1.8','-nowarn','-d',str(out)] if ecj else ['java','com.sun.tools.javac.Main','-source','8','-target','8','-Xlint:-options','-d',str(out)]
subprocess.run(cmd+list(map(str,files)),check=True)
for name in ['CapturePolicyTest','InterfacePolicyTest','RecordingListPolicyTest','EncryptedClipTest','AccessPolicyTest']:subprocess.run(['java','-Dqvr.strings='+str(root/'app/src/main/res/values/strings.xml'),'-cp',str(out),'uk.jj.qvrpro.'+name],check=True)
