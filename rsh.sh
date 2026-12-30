#!/bin/sh
# 用法: ./rsh.sh 'command'   在本机通过 ssh 执行远端命令
#       ./rsh.sh -t 'command'  分配 tty（需要交互式/需要 sudo 时）
#       ./rsh.sh -f 脚本       把本地脚本传到远端执行
HOST=yyqf@192.168.31.126
export SSHPASS='mikumiku'
OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null \
-o ConnectTimeout=10 -o PreferredAuthentications=password -o PubkeyAuthentication=no \
-o LogLevel=ERROR"

if [ "$1" = "-t" ]; then
  shift
  exec sshpass -e ssh -tt $OPTS "$HOST" "$@"
elif [ "$1" = "-f" ]; then
  shift
  exec sshpass -e ssh -tt $OPTS "$HOST" 'bash -s' < "$1"
else
  exec sshpass -e ssh $OPTS "$HOST" "$@"
fi
