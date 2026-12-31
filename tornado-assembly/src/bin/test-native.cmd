@echo off & setlocal
REM Copyright (c) 2024-2026, APT Group, Department of Computer Science,
REM The University of Manchester.
REM
REM Licensed under the Apache License, Version 2.0 (the "License");
REM you may not use this file except in compliance with the License.
REM You may obtain a copy of the License at
REM
REM http://www.apache.org/licenses/LICENSE-2.0
REM
REM Unless required by applicable law or agreed to in writing, software
REM distributed under the License is distributed on an "AS IS" BASIS,
REM WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
REM See the License for the specific language governing permissions and
REM limitations under the License.


for /f %%b in (%TORNADOVM_HOME%\etc\tornado.backend) do set backends=%%b

echo %backends% | findstr "opencl" >nul 2>nul
if not errorlevel 1 (
	echo:
	echo Testing the native OpenCL API
	echo:
	%TORNADOVM_HOME%\bin\tornado.exe uk.ac.manchester.tornado.drivers.opencl.tests.TestOpenCLJITCompiler
	%TORNADOVM_HOME%\bin\tornado.exe uk.ac.manchester.tornado.drivers.opencl.tests.TestOpenCLTornadoCompiler
)
