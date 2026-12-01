def matches_literal($name; $value):
  [.template.template.containers[0].env[]? | select(.name == $name)] |
  $value != "" and length == 1 and (.[0].value == $value and .[0].valueSource == null);

matches_literal("EXPECTED_REVISION"; $revision) and
matches_literal("TAG_URL"; $tag_url) and
matches_literal("SERVICE_URL"; $service_url)
