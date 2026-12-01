[.template.template.containers[0].env[] | select(.name == "EXPECTED_REVISION")] |
length == 1 and (.[0].value == $revision and .[0].valueSource == null)
