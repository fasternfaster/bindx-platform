# BindX native prerequisite check (docs/spec/SPEC_INFRA.md#req-infra-12).
#
# Reads cpp/native_prerequisites.json and verifies every entry whose role is
# "prerequisite" for ${ANDROID_ABI} before anything is configured. A file that is
# absent or does not match its recorded digest fails here, naming the path, its
# provenance class, and the command that supplies it. That is the whole point: a
# missing licensed SDK header or Sherpa prebuilt must not surface as a template
# error inside llama.cpp or as "no known rule to make it" inside ninja, and a file
# left over from an older build must not quietly decide what this build links.
#
# Digests are always verified. `python scripts/fetch_native_prerequisites.py --check`
# prints the same list from the same file before you configure.

function(bindx_check_native_prerequisites)
    set(_manifest "${CMAKE_CURRENT_SOURCE_DIR}/native_prerequisites.json")
    if(NOT EXISTS "${_manifest}")
        message(FATAL_ERROR
            "BindX native prerequisites: the manifest is missing at ${_manifest}. "
            "It is tracked in git; restore it.")
    endif()

    file(READ "${_manifest}" _json)
    string(JSON _count LENGTH "${_json}" entries)
    math(EXPR _last "${_count} - 1")

    set(_problems "")
    set(_checked 0)
    foreach(_i RANGE 0 ${_last})
        string(JSON _e GET "${_json}" entries ${_i})

        bindx_preq_field(_role _e role)
        if(NOT _role STREQUAL "prerequisite")
            continue()
        endif()

        bindx_preq_field(_abi _e abi)
        if(NOT _abi STREQUAL "any" AND NOT _abi STREQUAL "${ANDROID_ABI}")
            continue()
        endif()

        bindx_preq_field(_id _e id)
        bindx_preq_field(_class _e class)
        bindx_preq_field(_version _e version)
        bindx_preq_field(_remedy _e remedy)
        bindx_preq_field(_sha _e sha256)
        bindx_preq_field(_var _e path_from_var)

        if(_var)
            bindx_preq_field(_suffix _e path_suffix)
            set(_path "${${_var}}${_suffix}")
            set(_via "  (resolved from -D${_var}; build through Gradle, not by hand)")
        else()
            bindx_preq_field(_rel _e path)
            get_filename_component(_path "${CMAKE_CURRENT_SOURCE_DIR}/${_rel}" ABSOLUTE)
            set(_via "")
        endif()

        math(EXPR _checked "${_checked} + 1")

        # Track the file itself, so deleting it re-runs configure and this message,
        # rather than a later `ninja: error: ... missing and no known rule to make it`.
        # Only for paths in the tree: the Gradle-provided ONNX Runtime is rewritten
        # every build, and tracking it would force a reconfigure every time.
        if(NOT _var)
            set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${_path}")
        endif()

        if(NOT EXISTS "${_path}")
            string(APPEND _problems
                "\n  MISSING  [class ${_class}] ${_id}\n"
                "    path    : ${_path}${_via}\n"
                "    version : ${_version}\n"
                "    do this : ${_remedy}\n")
            continue()
        endif()

        if(_sha)
            file(SHA256 "${_path}" _found)
            if(NOT _found STREQUAL "${_sha}")
                string(APPEND _problems
                    "\n  CHANGED  [class ${_class}] ${_id}\n"
                    "    path    : ${_path}\n"
                    "    wanted  : ${_sha}\n"
                    "    found   : ${_found}\n"
                    "    version : ${_version}\n"
                    "    do this : ${_remedy}\n")
            endif()
        endif()
    endforeach()

    if(_problems)
        message(FATAL_ERROR
            "BindX native prerequisites: ${_problems}"
            "Native build prerequisites are declared in bindx-service/src/main/cpp/native_prerequisites.json "
            "and checked before add_subdirectory(llama.cpp). Class 1 (Qualcomm QAIRT) is licensed and is never "
            "downloaded or committed: place it per bindx-service/src/main/cpp/qnn/README.md. Class 2 is fetched by "
            "`python scripts/fetch_native_prerequisites.py`. See CONTRIBUTING.md and docs/spec/SPEC_INFRA.md#req-infra-12.")
    endif()

    message(STATUS "BindX native prerequisites: ${_checked} entries verified for ${ANDROID_ABI}.")
endfunction()

# Read one member of a JSON object into ${out}, treating null, "" and NOTFOUND as absent.
function(bindx_preq_field out obj key)
    string(JSON _v ERROR_VARIABLE _err GET "${${obj}}" ${key})
    if(_err OR NOT _v OR _v STREQUAL "null" OR _v STREQUAL "NOTFOUND")
        set(${out} "" PARENT_SCOPE)
    else()
        set(${out} "${_v}" PARENT_SCOPE)
    endif()
endfunction()
