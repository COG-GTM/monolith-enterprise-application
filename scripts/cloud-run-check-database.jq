def literal($name):
  [.env[]? | select(.name == $name)] |
  select(length == 1) | .[0] | select(.valueFrom == null and .valueSource == null) | .value | strings;

def decode_value:
  "0123456789abcdef" as $hex |
  gsub("%(?<byte>[0-9a-fA-F]{2})|\\+";
    if .byte == null then " "
    else (.byte | ascii_downcase | split("") | map(. as $digit | $hex | index($digit))) |
      [.[0] * 16 + .[1]] | implode
    end);

def options($name):
  map(split("=") | select((.[0] | ascii_downcase) == ($name | ascii_downcase)));

def decoded_values:
  map(.[1:] | join("=") | decode_value);

any(literal($password); length > 0) as $has_password |

($connection | test("^[^:]+:[^:]+:[a-z][a-z0-9-]{0,97}\\z")) and
(literal($url) | startswith("jdbc:mysql:///snowman?") and
  (split("?") | select(length == 2) | .[1] | split("&") |
    map(select(startswith("cloudSqlInstance="))) == ["cloudSqlInstance=" + $connection] and
    ($has_password or
      ((options("socketFactory") | decoded_values) == ["com.google.cloud.sql.mysql.SocketFactory"] and
       (options("enableIamAuth") |
         map(.[0]) == ["enableIamAuth"] and (decoded_values | map(ascii_downcase)) == ["true"]))))) and
(literal($user) == $account)
